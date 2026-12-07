package app.smsforwarder

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var urlEt: EditText
    private lateinit var secretEt: EditText
    private lateinit var portEt: EditText
    private lateinit var sendersEt: EditText
    private lateinit var accountsEt: EditText
    private lateinit var enabledSw: Switch
    private lateinit var httpsSw: Switch
    private lateinit var warnTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var shapeTv: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cfg = ConfigStore.load(this)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(pad, pad, pad, pad)

        fun label(t: String) {
            val tv = TextView(this)
            tv.text = t
            tv.setPadding(0, pad, 0, 0)
            root.addView(tv)
        }

        enabledSw = Switch(this)
        enabledSw.text = "فعال بودن ارسال"
        enabledSw.isChecked = cfg.enabled
        root.addView(enabledSw)

        label("لینک وب‌هوک (مثلاً https://example.com/webhook/payment/)")
        urlEt = EditText(this)
        urlEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        urlEt.setText(cfg.url)
        root.addView(urlEt)

        label("پورت (اگر در لینک نیست)")
        portEt = EditText(this)
        portEt.inputType = InputType.TYPE_CLASS_NUMBER
        portEt.setText(cfg.port)
        root.addView(portEt)

        label("رمز (همان رمز تنظیم‌شده در ربات)")
        secretEt = EditText(this)
        secretEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        secretEt.setText(cfg.secret)
        root.addView(secretEt)

        label("شناسه‌ی حساب‌ها: عدد حساب همان‌طور که در پیامک بانک چاپ می‌شود (با ویرگول جدا، حداقل ۴ رقم). پیامکی که این عدد را نداشته باشد نادیده گرفته می‌شود")
        accountsEt = EditText(this)
        accountsEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        accountsEt.setText(cfg.accountsRaw)
        root.addView(accountsEt)

        label("فرستنده‌های مجاز (اختیاری؛ شماره‌ی واقعی فرستنده نه نام مخاطب. اگر پر شود باید هم‌زمان رعایت شود)")
        sendersEt = EditText(this)
        sendersEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        sendersEt.setText(cfg.sendersRaw)
        root.addView(sendersEt)

        httpsSw = Switch(this)
        httpsSw.text = "فقط HTTPS (ارسال به http ممنوع)"
        httpsSw.isChecked = cfg.requireHttps
        httpsSw.setPadding(0, pad, 0, 0)
        root.addView(httpsSw)

        warnTv = TextView(this)
        warnTv.setTextColor(0xFFB00020.toInt())
        warnTv.setPadding(0, pad, 0, 0)
        root.addView(warnTv)

        fun button(t: String, onClick: () -> Unit) {
            val b = Button(this)
            b.text = t
            b.setOnClickListener { onClick() }
            root.addView(b)
        }

        button("ذخیره") { save() }
        button("اجازه‌ی دسترسی به پیامک") { askSmsPermission() }
        button("آزمایش اتصال و رمز") { selfTest() }
        button("صفر کردن شمارنده‌ها") { ConfigStore.resetCounters(this); refreshInfo() }
        button("تنظیمات باتری (محدودیت نداشته باشد)") {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }

        statusTv = TextView(this)
        statusTv.setPadding(0, pad, 0, 0)
        root.addView(statusTv)

        shapeTv = TextView(this)
        shapeTv.setPadding(0, pad, 0, 0)
        root.addView(shapeTv)

        val note = TextView(this)
        note.text = "فقط پیامک‌های «واریز» از فرستنده‌های مجاز شناسایی می‌شوند و فقط مبلغ آن‌ها به سرور می‌رود. " +
            "متن پیامک، شماره حساب و مانده هرگز ارسال یا ذخیره نمی‌شود. برداشت‌ها و پیامک‌های رمز پویا نادیده گرفته می‌شوند."
        note.setPadding(0, pad, 0, 0)
        root.addView(note)

        val sv = ScrollView(this)
        sv.addView(root)
        setContentView(sv)
        refreshWarning()

        if (!ConfigStore.disclosed(this)) showDisclosure()
    }

    override fun onResume() {
        super.onResume()
        refreshInfo()
    }

    private fun showDisclosure() {
        AlertDialog.Builder(this)
            .setTitle("قبل از شروع")
            .setMessage(
                "این برنامه فقط پیامک‌هایی را بررسی می‌کند که با «شناسه‌ی حساب» (و در صورت پر بودن، «فرستنده‌ی مجاز») مطابقت داشته باشند؛ بقیه‌ی پیامک‌ها نادیده گرفته می‌شوند.\n\n" +
                    "اگر پیامکی واریز به حساب خودت باشد، فقط یک خط کوتاه با مبلغ آن («واریز: مبلغ») به آدرسی که خودت وارد کرده‌ای فرستاده می‌شود. " +
                    "متن اصلی پیامک، شماره حساب و مانده فرستاده یا ذخیره نمی‌شود.\n\n" +
                    "پیامک‌های رمز پویا و برداشت هرگز فرستاده نمی‌شوند. روی همین گوشی فقط شمارنده‌ها، نام/شماره‌ی فرستنده‌ی آخرین پیامک ردشده و نسخه‌ی بدون رقم آخرین پیامک ناشناخته می‌ماند تا لیست مجاز و قالب بانک را درست کنی."
            )
            .setCancelable(false)
            .setPositiveButton("متوجه شدم") { _, _ -> ConfigStore.setDisclosed(this) }
            .show()
    }

    private fun refreshInfo() {
        val rej = ConfigStore.rejectedSender(this)
        statusTv.text = "وضعیت: " + ConfigStore.status(this) +
            "\nپیامک‌های رسیده به برنامه: " + ConfigStore.counter(this, "recv") +
            "\nردشده (فرستنده یا حساب مطابق نیست): " + ConfigStore.counter(this, "denied") +
            (if (rej.isEmpty()) "" else " (آخرین فرستنده: $rej)") +
            "\nرمز پویا (نادیده): " + ConfigStore.counter(this, "otp") +
            "  |  برداشت (نادیده): " + ConfigStore.counter(this, "debit") +
            "\nقالب ناشناخته: " + ConfigStore.counter(this, "unknown") +
            "  |  ارسال‌شده: " + ConfigStore.counter(this, "fwd")
        val s = ConfigStore.shape(this)
        shapeTv.text = if (s.isEmpty()) "" else "آخرین پیامک با قالب ناشناخته (ارقام پنهان؛ برای افزودن قالب بانک بفرست):\n$s"
    }

    private fun hasSmsPermission() =
        checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    private fun askSmsPermission() {
        if (!hasSmsPermission()) requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS), 1)
        else Toast.makeText(this, "دسترسی داده شده است", Toast.LENGTH_SHORT).show()
    }

    private fun refreshWarning() {
        val u = urlEt.text.toString().trim().lowercase()
        warnTv.text = if (u.startsWith("http://") || (u.isNotEmpty() && !u.contains("://")))
            "هشدار: آدرس http است؛ رمز و مبلغ بدون رمزگذاری می‌رود. بعد از آماده شدن HTTPS آن را عوض کن و سوییچ «فقط HTTPS» را روشن کن."
        else ""
    }

    private fun save(): Boolean {
        val url = urlEt.text.toString()
        val port = portEt.text.toString()
        val secret = secretEt.text.toString()
        if (Core.buildWebhookUrl(url, port) == null) {
            Toast.makeText(this, "آدرس یا پورت نامعتبر است", Toast.LENGTH_LONG).show()
            return false
        }
        if (!Core.secretLooksValid(secret)) {
            Toast.makeText(this, "رمز باید فقط حروف و عدد انگلیسی و بدون فاصله باشد", Toast.LENGTH_LONG).show()
            return false
        }
        ConfigStore.save(
            this, enabledSw.isChecked, url, secret, port,
            sendersEt.text.toString(), accountsEt.text.toString(), httpsSw.isChecked
        )
        refreshWarning()
        if (enabledSw.isChecked && !hasSmsPermission()) askSmsPermission()
        val saved = ConfigStore.load(this)
        if (enabledSw.isChecked && saved.senders.isEmpty() && saved.accounts.isEmpty()) {
            Toast.makeText(this, "هم شناسه‌ی حساب و هم فرستنده خالی است؛ چیزی ارسال نمی‌شود", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "ذخیره شد", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    private fun selfTest() {
        if (!save()) return
        val cfg = ConfigStore.load(this)
        statusTv.text = "در حال آزمایش..."
        Thread {
            val result = Net.selfTest(cfg)
            runOnUiThread { statusTv.text = "نتیجه‌ی آزمایش:\n$result" }
        }.start()
    }
}
