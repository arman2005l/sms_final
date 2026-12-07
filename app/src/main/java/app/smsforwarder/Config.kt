package app.smsforwarder

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class Config(
    val enabled: Boolean,
    val url: String,
    val secret: String,
    val port: String,
    val sendersRaw: String,
    val accountsRaw: String,
    val requireHttps: Boolean
) {
    val senders: List<String>
        get() = sendersRaw.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** Account numbers as digits only (Persian digits converted), at least 4 digits each. */
    val accounts: List<String>
        get() = accountsRaw.split(',', ';', '\n', ' ')
            .map { entry -> Core.normalize(entry).filter { ch -> ch.isDigit() } }
            .filter { digits -> digits.length >= 4 }
}

object ConfigStore {
    private const val PREFS = "cfg"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): Config {
        val p = prefs(ctx)
        return Config(
            enabled = p.getBoolean("enabled", false),
            url = p.getString("url", "") ?: "",
            secret = p.getString("secret", "") ?: "",
            port = p.getString("port", "") ?: "",
            sendersRaw = p.getString("senders", "") ?: "",
            accountsRaw = p.getString("accounts", "") ?: "",
            requireHttps = p.getBoolean("require_https", false)
        )
    }

    fun save(
        ctx: Context, enabled: Boolean, url: String, secret: String, port: String,
        senders: String, accounts: String, requireHttps: Boolean
    ) {
        prefs(ctx).edit()
            .putBoolean("enabled", enabled)
            .putString("url", url.trim())
            .putString("secret", secret)
            .putString("port", port.trim())
            .putString("senders", senders)
            .putString("accounts", accounts)
            .putBoolean("require_https", requireHttps)
            .apply()
    }

    fun deviceId(ctx: Context): String {
        val p = prefs(ctx)
        var id = p.getString("device_id", null)
        if (id == null) {
            id = UUID.randomUUID().toString().take(8)
            p.edit().putString("device_id", id).apply()
        }
        return id
    }

    fun disclosed(ctx: Context): Boolean = prefs(ctx).getBoolean("disclosed", false)

    fun setDisclosed(ctx: Context) {
        prefs(ctx).edit().putBoolean("disclosed", true).apply()
    }

    /** Only a short status line is stored. SMS bodies are never stored on the phone. */
    fun setStatus(ctx: Context, msg: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        prefs(ctx).edit().putString("status", "$t  $msg").apply()
    }

    fun status(ctx: Context): String = prefs(ctx).getString("status", "هنوز چیزی ارسال نشده") ?: ""

    fun bump(ctx: Context, key: String) {
        val p = prefs(ctx)
        p.edit().putInt("n_$key", p.getInt("n_$key", 0) + 1).apply()
    }

    fun counter(ctx: Context, key: String): Int = prefs(ctx).getInt("n_$key", 0)

    /** Last unrecognised SMS with every digit replaced by '#'. For debugging new bank formats only. */
    fun setShape(ctx: Context, shape: String) {
        prefs(ctx).edit().putString("last_shape", shape).apply()
    }

    fun shape(ctx: Context): String = prefs(ctx).getString("last_shape", "") ?: ""

    /** Sender address (never the text) of the last SMS rejected because it is not on the allow-list. */
    fun setRejectedSender(ctx: Context, sender: String) {
        prefs(ctx).edit().putString("last_rejected", sender.take(40)).apply()
    }

    fun rejectedSender(ctx: Context): String = prefs(ctx).getString("last_rejected", "") ?: ""

    fun resetCounters(ctx: Context) {
        val e = prefs(ctx).edit()
        for (k in listOf("recv", "denied", "otp", "fwd", "debit", "unknown")) e.remove("n_$k")
        e.remove("last_rejected").remove("last_shape").apply()
    }
}
