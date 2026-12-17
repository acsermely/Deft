package app.barebone.a11y

/**
 * What the launcher UI tells the `a11y` group, and asks it, without depending on it. Builds without the group
 * keep the defaults: no service, and the agent panel count is read by nobody.
 */
object A11yHooks {
    /** Set by the `a11y` group: true while the launcher's accessibility service runs. */
    @Volatile var serviceRunning: () -> Boolean = { false }

    /** How many agent panels are composed; the accessibility guard treats home as guarded while above 0. */
    @Volatile var agentPanelOpen = 0
        private set

    /** The home screen's agent panel was composed ([shown] true) or left composition. Main thread. */
    fun agentPanelShown(shown: Boolean) {
        agentPanelOpen = (agentPanelOpen + if (shown) 1 else -1).coerceAtLeast(0)
    }
}
