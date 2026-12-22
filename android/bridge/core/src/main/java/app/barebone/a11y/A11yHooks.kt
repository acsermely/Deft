package app.barebone.a11y

/**
 * A launcher window that shows different apps, some of which an accessibility holder must not read or touch. Asked
 * each time, so the answer may change while the window is open.
 */
interface GuardedWindow {
    val a11yGuarded: Boolean
}

/**
 * What the launcher UI tells the `a11y` group, and asks it, without depending on it. Builds without the group
 * keep the default: no service.
 */
object A11yHooks {
    /** Set by the `a11y` group: true while the launcher's accessibility service runs. */
    @Volatile var serviceRunning: () -> Boolean = { false }
}
