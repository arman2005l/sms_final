package app.smsforwarder

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

object Net {
    class Resp(val code: Int, val text: String)

    private fun read(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }?.take(2000) ?: ""
    }

    /** POST exactly as the bot's webhook expects: JSON body + X-Webhook-Secret header. */
    fun post(url: String, secret: String, body: String): Resp {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("X-Webhook-Secret", secret)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            return Resp(code, read(conn, code))
        } finally {
            conn.disconnect()
        }
    }

    fun get(url: String): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            val code = conn.responseCode
            return Resp(code, read(conn, code))
        } finally {
            conn.disconnect()
        }
    }

    /** Used by the "Test" button: health check, then a harmless POST that can never match a payment. */
    fun selfTest(cfg: Config): String {
        val url = Core.buildWebhookUrl(cfg.url, cfg.port) ?: return "آدرس نامعتبر است"
        if (cfg.requireHttps && url.startsWith("http://")) return "http مجاز نیست (سوییچ HTTPS روشن است)"
        val lines = ArrayList<String>()
        try {
            val health = Core.healthUrl(cfg.url, cfg.port)
            if (health != null) {
                val h = get(health)
                lines.add(if (h.code == 200) "سلامت سرویس: ✅" else "سلامت سرویس: ${h.code}")
            }
        } catch (e: Exception) {
            lines.add("سلامت سرویس: خطا (${e.javaClass.simpleName})")
        }
        try {
            val r = post(url, cfg.secret, Core.smsBody("test"))
            val txt = when {
                r.code == 200 && r.text.contains("amount_not_found") -> "رمز درست است ✅ (سرور آماده‌ی دریافت)"
                r.code == 200 && r.text.contains("auto_payment_disabled") -> "رمز درست است، ولی تأیید خودکار در ربات خاموش است"
                else -> Core.describeResponse(r.code, r.text).message
            }
            lines.add("آزمایش رمز: $txt")
        } catch (e: Exception) {
            lines.add("آزمایش رمز: اتصال ناموفق (${e.javaClass.simpleName})")
        }
        return lines.joinToString("\n")
    }
}

object Sender {
    fun enqueue(ctx: Context, jsonBody: String) {
        val req = OneTimeWorkRequestBuilder<SendWorker>()
            .setInputData(workDataOf("payload" to jsonBody))
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueue(req)
    }
}

/**
 * Sends one canonical credit line. Network errors / 5xx / 429 are retried with backoff
 * (survives offline phones and reboots); everything else is final. The server is
 * idempotent: a duplicate delivery cannot credit twice.
 */
class SendWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        val payload = inputData.getString("payload") ?: return Result.failure()
        val cfg = ConfigStore.load(ctx)

        val url = Core.buildWebhookUrl(cfg.url, cfg.port)
        if (url == null || cfg.secret.isEmpty()) {
            ConfigStore.setStatus(ctx, "خطا: تنظیمات ناقص است (آدرس یا رمز)")
            return Result.failure()
        }
        if (cfg.requireHttps && url.startsWith("http://")) {
            ConfigStore.setStatus(ctx, "ارسال نشد: http مجاز نیست (سوییچ HTTPS روشن است)")
            return Result.failure()
        }
        if (runAttemptCount >= 30) {
            ConfigStore.setStatus(ctx, "رها شد: ۳۰ بار تلاش ناموفق")
            return Result.failure()
        }

        return try {
            val r = Net.post(url, cfg.secret, payload)
            val v = Core.describeResponse(r.code, r.text)
            ConfigStore.setStatus(ctx, v.message)
            when (v.outcome) {
                Outcome.DONE -> Result.success()
                Outcome.RETRY -> Result.retry()
                Outcome.FAIL -> Result.failure()
            }
        } catch (e: IOException) {
            ConfigStore.setStatus(ctx, "اتصال ناموفق، دوباره تلاش می‌شود")
            Result.retry()
        } catch (e: Exception) {
            ConfigStore.setStatus(ctx, "خطا: ${e.javaClass.simpleName}")
            Result.failure()
        }
    }
}
