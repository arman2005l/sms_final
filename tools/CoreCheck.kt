import app.smsforwarder.*

var fails = 0
fun check(name: String, ok: Boolean) {
    if (!ok) { fails++; println("FAIL: $name") } else println("ok:   $name")
}

fun main() {
    // Formats supplied by the owner (account numbers replaced by zeros).
    val mellat = "بانک ملت\nحساب0000000000\nواریز10,000,000\nمانده11,299,302\n05/09/11-15:31"
    val melli = "بانك ملي ايران\nانتقالي:700,000,000+\nحساب:00000\nمانده:782,960,194\n0911-15:25"
    val tejarat = "*بانک تجارت*  \nحساب: 0000000000000  \nواریز: 5,000,000 ریال  \nاز طريق: شتاب   \nمانده: 6,273,561 ریال  \n1405/09/06 \n20:52"

    check("mellat credit", Core.parse(mellat).let { it.kind == Kind.CREDIT && it.amountRial == 10_000_000L })
    check("melli credit (Arabic yeh, trailing +)", Core.parse(melli).let { it.kind == Kind.CREDIT && it.amountRial == 700_000_000L })
    check("tejarat credit", Core.parse(tejarat).let { it.kind == Kind.CREDIT && it.amountRial == 5_000_000L })
    check("persian digits", Core.parse("واریز۱۰٬۰۰۰٬۰۰۰\nمانده۱۱٬۲۹۹٬۳۰۲").let { it.kind == Kind.CREDIT && it.amountRial == 10_000_000L })

    check("melli debit (-)", Core.parse("بانك ملي ايران\nانتقالي:700,000,000-\nمانده:82,960,194").kind == Kind.DEBIT)
    check("mellat debit (برداشت)", Core.parse("بانک ملت\nبرداشت10,000,000\nمانده1,299,302").kind == Kind.DEBIT)
    check("melli without sign is not forwarded", Core.parse("بانك ملي ايران\nانتقالي:700,000,000\nمانده:782,960,194").kind == Kind.UNKNOWN)
    check("two different credit amounts = unknown (memo injection)",
        Core.parse("بانک تجارت\nواریز: 5,000,000 ریال\nشرح: واریز: 999,999 ریال").kind == Kind.UNKNOWN)
    check("debit word in memo = not forwarded",
        Core.parse("بانک تجارت\nواریز: 5,000,000 ریال\nشرح: برداشت 12,000").kind == Kind.DEBIT)
    check("toman unit converted to rial", Core.parse("واریز: 500,000 تومان").amountRial == 5_000_000L)
    check("no label = unknown", Core.parse("سلام، فردا میای؟ 20,000").kind == Kind.UNKNOWN)
    check("date line never read as amount", Core.parse("حساب:1\n05/09/11-15:31").kind == Kind.UNKNOWN)

    val allowed = listOf("BankMellat", "30001234")
    val d1 = Core.decide("BankMellat", mellat, allowed)
    check("decide -> Send with canonical body", d1 is Decision.Send && d1.body == "واریز: 10000000")
    check("decide: sender not allowed", Core.decide("Mom", mellat, allowed) is Decision.NotAllowed)
    check("decide: empty allow-list forwards nothing", Core.decide("BankMellat", mellat, emptyList()) is Decision.NotAllowed)
    check("decide: otp", Core.decide("BankMellat", "رمز پویا: 123456\nواریز10,000", allowed) is Decision.Otp)
    check("decide: otp (Arabic yeh)", Core.decide("BankMellat", "رمز يکبار مصرف 123456", allowed) is Decision.Otp)
    check("decide: debit", Core.decide("30001234", "برداشت10,000,000", allowed) is Decision.Debit)
    val u = Core.decide("BankMellat", "یه پیام جدید 5,000", allowed)
    check("decide: unknown carries a digit-free shape", u is Decision.Unknown && u.shape.none { it.isDigit() })
    check("sender digit suffix", Core.senderAllowed("+9830001234", allowed))

    check("smsBody json", Core.smsBody("واریز: 1\n\"x\"") == "{\"sms_body\":\"واریز: 1\\n\\\"x\\\"\"}")

    check("url add port", Core.buildWebhookUrl("http://1.2.3.4/webhook/payment/", "8100") == "http://1.2.3.4:8100/webhook/payment/")
    check("url no scheme", Core.buildWebhookUrl("example.com/webhook/payment/", "8443") == "http://example.com:8443/webhook/payment/")
    check("url keep own port", Core.buildWebhookUrl("https://example.com:9000/webhook/payment/", "") == "https://example.com:9000/webhook/payment/")
    check("url bad port", Core.buildWebhookUrl("https://example.com/x", "99999") == null)
    check("url ftp rejected", Core.buildWebhookUrl("ftp://example.com", "21") == null)
    check("health url", Core.healthUrl("https://example.com:8443/webhook/payment/", "") == "https://example.com:8443/")
    check("secret ascii only", Core.secretLooksValid("abc123XYZ") && !Core.secretLooksValid("رمز") && !Core.secretLooksValid("a b"))

    check("200 matched", Core.describeResponse(200, "{\"ok\": true, \"matched\": true, \"payment_id\": 3}").message.startsWith("✅"))
    check("200 no pending", Core.describeResponse(200, "{\"ok\": false, \"matched\": false, \"amount_rial\": 5}").outcome == Outcome.DONE)
    check("200 disabled", Core.describeResponse(200, "{\"ok\": false, \"error\": \"auto_payment_disabled\"}").message.contains("خاموش"))
    check("401 fail", Core.describeResponse(401, "{}").outcome == Outcome.FAIL)
    check("403 fail", Core.describeResponse(403, "{}").outcome == Outcome.FAIL)
    check("404 fail", Core.describeResponse(404, "{}").outcome == Outcome.FAIL)
    check("429 retry", Core.describeResponse(429, "{}").outcome == Outcome.RETRY)
    check("502 retry", Core.describeResponse(502, "").outcome == Outcome.RETRY)


    // --- account-number identity filter (replaces the sender check when the sender list is empty) ---
    val acctM = listOf("0000000000")
    val acctT = listOf("0000000000000")
    check("accounts only: mellat passes from any sender", Core.decide("whatever", mellat, emptyList(), acctM) is Decision.Send)
    check("accounts only: tejarat passes", Core.decide("x", tejarat, emptyList(), acctT) is Decision.Send)
    check("forged credit from a stranger is rejected",
        Core.decide("+989121234567", "واریز: 5,000,000+", emptyList(), acctM) is Decision.NotAllowed)
    check("forged credit with wrong account is rejected",
        Core.decide("+989121234567", "حساب1234567\nواریز5,000,000", emptyList(), acctM) is Decision.NotAllowed)
    check("both lists empty forwards nothing", Core.decide("BankMellat", mellat, emptyList(), emptyList()) is Decision.NotAllowed)
    check("sender AND account must both pass", Core.decide("Mom", mellat, listOf("BankMellat"), acctM) is Decision.NotAllowed)
    check("sender AND account pass", Core.decide("BankMellat", mellat, listOf("BankMellat"), acctM) is Decision.Send)
    check("persian digits in the account number",
        Core.decide("x", "بانک ملت\nحساب۷۷۳۰۰۲۰۱۰۷\nواریز۱۰٬۰۰۰٬۰۰۰", emptyList(), listOf("7730020107")) is Decision.Send)
    check("account needs 4+ digits", !Core.accountMatches("حساب12 واریز5,000", listOf("12")))
    check("otp still blocked when account matches",
        Core.decide("x", "حساب0000000000 رمز پویا 123456 واریز10,000", emptyList(), acctM) is Decision.Otp)

    println(if (fails == 0) "ALL PASSED" else "$fails FAILED")
}
