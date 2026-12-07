package app.smsforwarder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/**
 * Receives incoming SMS. A message leaves the phone ONLY if:
 *   1) forwarding is switched on,
 *   2) it passes the identity check you configured (sender allow-list and/or your account numbers),
 *   3) it is not a one-time-code message,
 *   4) it is clearly a bank CREDIT, and then only its amount is sent ("واریز: <rial>").
 * Debits and unrecognised messages are never sent. Nothing about the SMS text is stored
 * except, for unrecognised ones, a copy with every digit replaced by '#'.
 */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val cfg = ConfigStore.load(context)
        if (!cfg.enabled) return

        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val parts = LinkedHashMap<String, StringBuilder>()
        for (m in msgs) {
            val from = m.originatingAddress ?: continue
            parts.getOrPut(from) { StringBuilder() }.append(m.messageBody ?: "")
        }

        for ((from, sb) in parts) {
            ConfigStore.bump(context, "recv")
            when (val d = Core.decide(from, sb.toString(), cfg.senders, cfg.accounts)) {
                is Decision.NotAllowed -> {
                    ConfigStore.bump(context, "denied")
                    ConfigStore.setRejectedSender(context, from)
                }
                is Decision.Otp -> ConfigStore.bump(context, "otp")
                is Decision.Send -> {
                    ConfigStore.bump(context, "fwd")
                    Sender.enqueue(context, Core.smsBody(d.body))
                }
                is Decision.Debit -> ConfigStore.bump(context, "debit")
                is Decision.Unknown -> {
                    ConfigStore.bump(context, "unknown")
                    ConfigStore.setShape(context, d.shape)
                }
            }
        }
    }
}
