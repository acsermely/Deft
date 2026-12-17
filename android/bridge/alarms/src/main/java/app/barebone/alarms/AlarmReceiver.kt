package app.barebone.alarms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val webAppId = intent?.getStringExtra(EXTRA_WEB_APP_ID) ?: return
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID) ?: return
        // In-process (no service start, which Android refuses here for an inexact alarm); within goAsync's budget.
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AlarmDelivery.deliver(context.applicationContext, webAppId, alarmId)
            } catch (e: Exception) {
                Log.w("AlarmReceiver", "alarm delivery failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_WEB_APP_ID = "webAppId"
        const val EXTRA_ALARM_ID = "alarmId"

        fun intent(context: Context, webAppId: String, alarmId: String): Intent =
            Intent(context, AlarmReceiver::class.java).apply {
                putExtra(EXTRA_WEB_APP_ID, webAppId)
                putExtra(EXTRA_ALARM_ID, alarmId)
            }
    }
}
