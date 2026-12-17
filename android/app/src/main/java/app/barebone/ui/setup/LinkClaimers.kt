package app.barebone.ui.setup

import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Installed Android apps that open web links themselves: domains Android verified for them, or that the user
 * picked in "Open by default". Barebone's link routing only sees links those apps leave alone, so setup lists them
 * with a button to their "Open by default" page, where the user can turn the links off.
 */
object LinkClaimers {
    data class Claimer(val packageName: String, val label: String, val domains: List<String>)

    /**
     * Domains [hosts] (host to DomainVerificationUserState.DOMAIN_STATE_*) that open in the app: verified or
     * selected, and only while the app may handle links at all. Sorted, at most [limit]. Pure.
     */
    fun claimedDomains(hosts: Map<String, Int>, linkHandlingAllowed: Boolean, limit: Int = 4): List<String> {
        if (!linkHandlingAllowed) return emptyList()
        return hosts.filterValues { it == VERIFIED || it == SELECTED }.keys.sorted().take(limit)
    }

    // Mirrors of DomainVerificationUserState.DOMAIN_STATE_VERIFIED / _SELECTED, so the pure part needs no Android.
    const val SELECTED = 1
    const val VERIFIED = 2

    /**
     * The launchable apps ([packages] with their labels) that claim web links. Empty below Android 12, which has
     * no per-domain state to read.
     * Checked on an SM-A165F (Android 16): YouTube, WhatsApp, X and others are listed with their domains, and the
     * button opens the app's "Open by default" page.
     * DEVICE-UNCHECKED (link-claimers): check that the list is empty for a fresh profile with no such apps.
     */
    fun find(context: Context, packages: Map<String, String>): List<Claimer> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyList()
        val dvm = context.getSystemService(DomainVerificationManager::class.java) ?: return emptyList()
        return packages.mapNotNull { (pkg, label) ->
            if (pkg == context.packageName) return@mapNotNull null
            val state: DomainVerificationUserState = runCatching { dvm.getDomainVerificationUserState(pkg) }.getOrNull()
                ?: return@mapNotNull null
            val domains = claimedDomains(state.hostToStateMap, state.isLinkHandlingAllowed)
            if (domains.isEmpty()) null else Claimer(pkg, label, domains)
        }.sortedBy { it.label.lowercase() }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    fun openByDefaultIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
