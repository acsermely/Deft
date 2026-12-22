package app.barebone.ui.setup

/**
 * Which setup step is current. Pure, so the order is unit-tested. Steps go home app, then default browser, then building
 * the first app; the current one is the first that is neither done nor skipped. A role step is done when Barebone holds
 * its role. Building is the end of setup: it is never done here, its button leaves setup for the Agent.
 */
object SetupSteps {
    enum class Step { HOME, BROWSER, BUILD }

    /** The Store sample (samples/store), which lists the other samples with an Install link for each ([StarterApps]). */
    const val STORE_ORIGIN = "https://store.app.acsermely.hu"

    /**
     * What the Agent needs to sign in, build and work on files, asked together on the last step so the first app is not interrupted by
     * one question after another. The rest it declares (photos, dictation) is asked when first used.
     */
    val BUILD_CAPABILITIES = listOf(
        "apps.develop", "auth.session", "keystore", "foreground", "notifications.post",
        "files.read", "files.write", "files.all",
    )

    data class Status(
        val home: Boolean,
        val browser: Boolean,
        /** The browser role exists on this phone; without it the step is a link to Default apps, which we can't read back. */
        val browserAvailable: Boolean,
    )

    fun done(step: Step, s: Status): Boolean = when (step) {
        Step.HOME -> s.home
        Step.BROWSER -> s.browser
        Step.BUILD -> false
    }

    fun current(s: Status, skipped: Set<Step>): Step =
        Step.entries.first { it == Step.BUILD || (!done(it, s) && it !in skipped) }

    fun visible(): List<Step> = Step.entries
}

/**
 * Whether the home screen should bring setup back to the front. Accepting the home-app prompt makes Android start
 * the (new) home screen, which covers setup; without this the user lands on home with the browser step
 * not done. Setup arms it before a role prompt; the result narrows it to a short window, because the home start
 * comes right after the result (or, on some phones, just before it). Done, Not now and Back disarm it.
 * Times are [android.os.SystemClock.elapsedRealtime] millis. Pure.
 */
data class SetupReturn(val until: Long = 0L) {
    fun armed(now: Long): SetupReturn = SetupReturn(now + PROMPT_OPEN_MS)
    fun resultArrived(now: Long): SetupReturn = if (until == 0L) this else SetupReturn(maxOf(now + AFTER_RESULT_MS, 0L))
    fun shouldReturn(now: Long): Boolean = until != 0L && now <= until

    companion object {
        /** A role prompt left open longer than this no longer pulls setup back. */
        const val PROMPT_OPEN_MS = 5 * 60_000L
        const val AFTER_RESULT_MS = 5_000L
    }
}
