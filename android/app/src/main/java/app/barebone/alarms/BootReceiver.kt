package app.barebone.alarms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.barebone.BareboneApp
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
                val repo = BareboneApp.instance.repository
                val appContext = context.applicationContext
                // Alarms do not survive a reboot; re-arm the daily special-access review.
                // The process start that delivered this broadcast has already run today's check.
                step("special review") { app.barebone.special.SpecialReviewRunner.ensureScheduled(appContext) }
                // Each bridge module re-arms what Android dropped on reboot (alarms, geofences).
                stepSuspend("modules") { app.barebone.bridge.BridgeModules.onBoot(appContext) }
                // `boot` trigger. BOOT_COMPLETED is exempt from Android 12+ background
                // start limits, so the service may be started from here.
                step("boot trigger") {
                    app.barebone.background.BackgroundWake.wake(
                        appContext,
                        app.barebone.background.BackgroundTriggers.BOOT,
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
