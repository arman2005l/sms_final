package app.smsforwarder

import java.net.URI

enum class Kind { CREDIT, DEBIT, UNKNOWN }

data class Parsed(val kind: Kind, val amountRial: Long?)

enum class Outcome { DONE, RETRY, FAIL }

data class Verdict(val outcome: Outcome, val message: String)

sealed class Decision {
    object NotAllowed : Decision()
    object Otp : Decision()
    object Debit : Decision()
    data class Unknown(val shape: String) : Decision()
    data class Send(val body: String, val amountRial: Long) : Decision()
}

/**
 * Pure logic (no Android APIs) so it can be tested on a plain JVM.
 *
 * Design: the phone does NOT forward the raw SMS. It recognises a bank "credit" SMS,
 * extracts only the amount, and sends the server one short canonical line
 * ("واریز: <amount in rial>") that the bot's own parser already understands.
 * Account numbers, balances and any free-text memo never leave the phone,
 * and debit / unknown messages are never forwarded.
 */
object Core {

    private val OTP_WORDS = listOf(
        "رمز پویا", "رمز یکبار", "رمز یک بار", "رمز دوم", "رمز ورود", "کد تایید", "کد تأیید",
        "کد فعال", "کد ورود", "otp", "cvv2", "verification code", "one-time"
    )

    private val CREDIT_LABELS = setOf("واریز", "دریافت", "افزایش")
    private val DEBIT_LABELS = setOf("برداشت", "پرداخت", "خرید", "کسر")

    // label [optional colon] [optional sign] amount [optional sign glued to the amount]
    //   Mellat : "واریز10,000,000"          (no colon)
    //   Melli  : "انتقالي:700,000,000+"     (Arabic yeh, sign at the end)
    //   Tejarat: "واریز: 5,000,000 ریال"
    private val TX = Regex(
        "(واریز|انتقالی|انتقال|دریافت|افزایش|برداشت|پرداخت|خرید|کسر)" +
            "[ \\t]*:?[ \\t]*([+\\-])?[ \\t]*(\\d[\\d,]*)([+\\-])?"
    )

    /** Unifies Arabic/Persian letter and digit variants and removes invisible characters. */
    fun normalize(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when {
                ch in '\u06F0'..'\u06F9' -> sb.append('0' + (ch - '\u06F0'))
                ch in '\u0660'..'\u0669' -> sb.append('0' + (ch - '\u0660'))
                ch == '\u066C' || ch == '\u060C' -> sb.append(',')
                ch == '\u064A' || ch == '\u0649' -> sb.append('\u06CC')
                ch == '\u0643' -> sb.append('\u06A9')
                ch in '\u064B'..'\u065F' -> {}
                ch == '\u0640' -> {}
                ch == '\u200C' || ch == '\u00A0' -> sb.append(' ')
                ch in '\u200B'..'\u200F' || ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069' || ch == '\uFEFF' -> {}
                ch == '\uFF1A' -> sb.append(':')
                ch == '\u2212' -> sb.append('-')
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace("\r\n", "\n").replace('\r', '\n')
    }

    /**
     * The SMS must contain one of the account numbers you listed (digits as printed by the bank).
     * Needs at least 4 digits per entry. This is what stops a forged "واریز" SMS from a stranger.
     */
    fun accountMatches(body: String, accounts: List<String>): Boolean {
        if (accounts.isEmpty()) return false
        val text = normalize(body)
        return accounts.any { it.length >= 4 && text.contains(it) }
    }

    fun isOtp(body: String): Boolean {
        val lower = normalize(body).lowercase()
        return OTP_WORDS.any { lower.contains(it) }
    }

    /** Only senders on the allow-list pass. Empty list = nothing passes. */
    fun senderAllowed(sender: String, allowed: List<String>): Boolean {
        if (allowed.isEmpty()) return false
        val s = sender.trim().replace(" ", "")
        return allowed.any { raw ->
            val e = raw.trim().replace(" ", "")
            e.isNotEmpty() && (
                s.equals(e, ignoreCase = true) ||
                    (e.all { it.isDigit() } && s.endsWith(e))
                )
        }
    }

    /**
     * Conservative classifier. CREDIT only when it is clearly a deposit with ONE consistent amount.
     * Any debit wording or minus sign => DEBIT. Anything ambiguous (two different amounts,
     * "انتقال" without a sign, ...) => UNKNOWN, which is never forwarded.
     */
    fun parse(raw: String): Parsed {
        val text = normalize(raw)
        val kinds = ArrayList<Kind>()
        val amounts = LinkedHashSet<Long>()
        for (m in TX.findAll(text)) {
            val label = m.groupValues[1]
            val lead = m.groupValues[2]
            val trail = m.groupValues[4]
            val digits = m.groupValues[3].replace(",", "")
            val base = digits.toLongOrNull() ?: continue
            if (base <= 0L || base > 9_999_999_999_999L) continue

            val sign = when {
                lead.isNotEmpty() && trail.isNotEmpty() && lead != trail -> "?"
                trail.isNotEmpty() -> trail
                else -> lead
            }
            val kind = when {
                sign == "?" -> Kind.UNKNOWN
                label in DEBIT_LABELS -> Kind.DEBIT
                sign == "-" -> Kind.DEBIT
                label in CREDIT_LABELS -> Kind.CREDIT
                sign == "+" -> Kind.CREDIT
                else -> Kind.UNKNOWN
            }
            val tail = text.substring(m.range.last + 1, minOf(text.length, m.range.last + 13))
            val amount = if (tail.contains("تومان")) base * 10 else base
            kinds.add(kind)
            amounts.add(amount)
        }
        if (kinds.isEmpty()) return Parsed(Kind.UNKNOWN, null)
        if (kinds.any { it == Kind.DEBIT }) return Parsed(Kind.DEBIT, null)
        if (kinds.all { it == Kind.CREDIT } && amounts.size == 1) return Parsed(Kind.CREDIT, amounts.first())
        return Parsed(Kind.UNKNOWN, null)
    }

    /** Same text with every digit replaced by '#': safe to show/share for debugging a new bank format. */
    fun maskShape(raw: String): String {
        val sb = StringBuilder()
        for (ch in raw.take(400)) sb.append(if (ch.isDigit()) '#' else ch)
        return sb.toString()
    }

    /**
     * Identity check first: at least one of {senders, accounts} must be configured, and every
     * configured one must pass. With only accounts set, the sender is ignored (banks may change numbers).
     */
    fun decide(
        sender: String, body: String, allowed: List<String>, accounts: List<String> = emptyList()
    ): Decision {
        if (allowed.isEmpty() && accounts.isEmpty()) return Decision.NotAllowed
        if (allowed.isNotEmpty() && !senderAllowed(sender, allowed)) return Decision.NotAllowed
        if (accounts.isNotEmpty() && !accountMatches(body, accounts)) return Decision.NotAllowed
        if (isOtp(body)) return Decision.Otp
        val p = parse(body)
        return when (p.kind) {
            Kind.CREDIT -> Decision.Send("واریز: ${p.amountRial}", p.amountRial ?: 0L)
            Kind.DEBIT -> Decision.Debit
            Kind.UNKNOWN -> Decision.Unknown(maskShape(body))
        }
    }

    /** Combines the "webhook link" and "port" fields into one URL. */
    fun buildWebhookUrl(link: String, port: String): String? {
        var l = link.trim()
        if (l.isEmpty()) return null
        if (!l.contains("://")) l = "http://$l"
        val u = try {
            URI(l)
        } catch (e: Exception) {
            return null
        }
        val scheme = u.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = u.host ?: return null
        val p = port.trim()
        val finalPort: Int = if (p.isNotEmpty()) {
            val n = p.toIntOrNull() ?: return null
            if (n !in 1..65535) return null
            n
        } else {
            u.port
        }
        val path = u.rawPath ?: ""
        val query = if (u.rawQuery != null) "?${u.rawQuery}" else ""
        val portPart = if (finalPort == -1) "" else ":$finalPort"
        return "$scheme://$host$portPart$path$query"
    }

    /** Base URL ("scheme://host:port/") used for the health check. */
    fun healthUrl(link: String, port: String): String? {
        val full = buildWebhookUrl(link, port) ?: return null
        val u = URI(full)
        val portPart = if (u.port == -1) "" else ":${u.port}"
        return "${u.scheme}://${u.host}$portPart/"
    }

    fun secretLooksValid(secret: String): Boolean =
        secret.isNotEmpty() && secret.all { it.code in 33..126 }

    fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    /** The exact body the bot's webhook expects. */
    fun smsBody(text: String): String = "{\"sms_body\":${jsonString(text)}}"

    private val RE_OK = Regex("\"ok\"\\s*:\\s*(true|false)")
    private val RE_MATCHED = Regex("\"matched\"\\s*:\\s*(true|false)")
    private val RE_ERROR = Regex("\"error\"\\s*:\\s*\"([^\"]*)\"")

    /** Turns the server's reply into: done / retry / fail + a short Persian status line. */
    fun describeResponse(code: Int, body: String): Verdict {
        when {
            code == 401 -> return Verdict(Outcome.FAIL, "رمز اشتباه است (۴۰۱)")
            code == 403 -> return Verdict(Outcome.FAIL, "در ربات هنوز رمز وب‌هوک تنظیم نشده (۴۰۳)")
            code == 404 -> return Verdict(Outcome.FAIL, "آدرس اشتباه است (۴۰۴)")
            code == 400 -> return Verdict(Outcome.FAIL, "سرور بدنه را نپذیرفت (۴۰۰)")
            code == 429 -> return Verdict(Outcome.RETRY, "تعداد درخواست زیاد است، دوباره تلاش می‌شود")
            code >= 500 -> return Verdict(Outcome.RETRY, "خطای سرور $code، دوباره تلاش می‌شود")
            code !in 200..299 -> return Verdict(Outcome.FAIL, "پاسخ غیرمنتظره $code")
        }
        val ok = RE_OK.find(body)?.groupValues?.get(1) == "true"
        val matchedRaw = RE_MATCHED.find(body)?.groupValues?.get(1)
        val error = RE_ERROR.find(body)?.groupValues?.get(1)
        return when {
            ok && matchedRaw == "true" -> Verdict(Outcome.DONE, "✅ پرداخت تأیید شد")
            error == "auto_payment_disabled" ->
                Verdict(Outcome.DONE, "ارسال شد، اما تأیید خودکار در ربات خاموش است")
            error == "already_handled" -> Verdict(Outcome.DONE, "این پرداخت قبلاً تأیید شده بود")
            error == "amount_not_found" -> Verdict(Outcome.DONE, "سرور مبلغ را از متن پیدا نکرد")
            matchedRaw == "false" -> Verdict(Outcome.DONE, "ارسال شد؛ پرداخت منتظر این مبلغ پیدا نشد")
            else -> Verdict(Outcome.DONE, "ارسال شد (۲۰۰)")
        }
    }
}
