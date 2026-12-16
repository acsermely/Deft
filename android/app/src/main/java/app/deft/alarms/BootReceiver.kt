package app.deft.alarms

import app.deft.flavor.FlavorFeatures
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.deft.DeftApp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        val handler = CoroutineExceptionHandler { _, t -> Log.e(TAG, "boot work failed", t) }
        CoroutineScope(SupervisorJob() + Dispatchers.IO + handler).launch {
            try {
                val repo = DeftApp.instance.repository
                val now = System.currentTimeMillis()
                val appContext = context.applicationContext
                // Alarms do not survive a reboot; re-arm the daily special-access review.
                // The process start that delivered this broadcast has already run today's check.
                step("special review") { app.deft.special.SpecialReviewRunner.ensureScheduled(appContext) }
                // One failing alarm does not cost the others or the steps below.
                val rows = step("alarms") { repo.pendingAlarms() }.orEmpty()
                for (row in rows) {
                    stepSuspend("alarm") {
                        if (row.triggerAt > now) {
                            AlarmScheduler.schedule(appContext, row)
                        } else {
                            AlarmDelivery.deliver(appContext, row.webAppId, row.id)
                        }
                    }
                }
                // Android forgets proximity alerts on reboot; register the geofences again.
                stepSuspend("flavor") { FlavorFeatures.onBoot(appContext, repo) }
                // Each bridge module re-arms what Android dropped on reboot.
                stepSuspend("modules") { app.deft.bridge.BridgeModules.onBoot(appContext) }
                // `boot` trigger. BOOT_COMPLETED is exempt from Android 12+ background
                // start limits, so the service may be started from here.
                step("boot trigger") {
                    app.deft.background.BackgroundWake.wake(
                        appContext,
                        app.deft.background.BackgroundTriggers.BOOT,
                        "{}",
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun stepSuspend(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "boot step $name failed", e)
        }
    }

    private inline fun <T> step(name: String, block: () -> T): T? =
        runCatching(block).onFailure { Log.w(TAG, "boot step $name failed", it) }.getOrNull()

    private companion object {
        const val TAG = "BootReceiver"
    }
}
