package app.barebone.bridge.modules

import android.os.SystemClock
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.CallRate
import app.barebone.bridge.NetFetchSpec
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted

/**
 * `net.fetch`: a native GET/HEAD with no CORS rules and no cookies, for feeds and public endpoints the web
 * page cannot read. It needs no capability: any public https URL may be read. Policy lives in [NetFetchSpec]; the checked client is [NetFetchClient],
 * which the agent's web tools share.
 */
class NetFetchModule(private val service: BridgeHost) : BridgeModule {
    override fun handles(method: String) = method == NetFetchSpec.METHOD

    private val rate = CallRate(NetFetchSpec.RATE_PER_MINUTE, 60_000L)

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        if (!rate.tryAcquire(request.webAppId, SystemClock.elapsedRealtime())) {
            return BridgeOutcome.Err(BridgeErrors.RATE_LIMITED, "At most ${NetFetchSpec.RATE_PER_MINUTE} fetches a minute")
        }
        val args = when (val parsed = NetFetchClient.parse(request.args)) {
            is NetFetchClient.Parsed.Bad -> return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, parsed.message)
            is NetFetchClient.Parsed.Ok -> parsed.args
        }
        val repo = service.repository
        repo.getApp(request.webAppId) ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "Unknown app")
        // Any public https URL: no per-app origin list. The LAN needs net.local.
        val local = holds(request.webAppId, Capability.NET_LOCAL)
        return NetFetchClient.fetch(args.target, args.method, args.mode, args.headers, emptyList(), open = true, local = local)
    }

    private suspend fun holds(webAppId: String, cap: Capability): Boolean {
        val repo = service.repository
        return cap in repo.declaredCapabilities(webAppId) && repo.grantLevel(webAppId, cap).isGranted()
    }
}
