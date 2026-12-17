package app.barebone.bridge.modules

import android.app.usage.UsageStatsManager
import android.content.Context
import app.barebone.bridge.UsageSpec
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.HostSurfaces
import app.barebone.bridge.jsonArg
import app.barebone.special.SystemAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// DEVICE-UNCHECKED (app list, launch, usage stats and per-app device id): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: an app granted apps.list, android.usage.read and device.id lists apps, launches one, shows per-app usage for today and gets a stable device id.
// Remove this note once checked.
/**
 * `android.usage.stats` (SPECIAL exclusive `android.usage.read`): foreground time per app between two
 * times, from Android's usage statistics. Needs the Usage access switch the user turns on in
 * system settings; without it the call returns `os_permission_missing`. Foreground only.
 */
class UsageModule(private val context: Context) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        if (request.method != "android.usage.stats") return BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        HostSurfaces.forRequest(request)
            ?: return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, BridgeErrors.NOT_ON_SCREEN)
        val (since, until) = UsageSpec.usageRange(jsonArg(request.args, "sinceMs"), jsonArg(request.args, "untilMs"))
            ?: return BridgeOutcome.Err(
                BridgeErrors.INVALID_ARGS,
                "sinceMs must be before untilMs, and the window at most 366 days",
            )
        if (!SystemAccess.USAGE_ACCESS.isGranted(context)) {
            return BridgeOutcome.Err(BridgeErrors.OS_PERMISSION_MISSING, "Usage access")
        }
        val usage = context.getSystemService(UsageStatsManager::class.java)
            ?: return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Usage statistics are not available on this phone")
        return withContext(Dispatchers.IO) {
            try {
                val rows = usage.queryAndAggregateUsageStats(since, until).values
                    .filter { it.totalTimeInForeground > 0 }
                    .sortedByDescending { it.totalTimeInForeground }
                BridgeOutcome.Ok(
                    buildJsonArray {
                        for (row in rows) {
                            add(
                                buildJsonObject {
                                    put("package", row.packageName)
                                    put("foregroundMs", row.totalTimeInForeground)
                                    put("lastUsed", row.lastTimeUsed)
                                },
                            )
                        }
                    },
                )
            } catch (_: SecurityException) {
                BridgeOutcome.Err(BridgeErrors.OS_PERMISSION_MISSING, "Usage access")
            }
        }
    }
}
