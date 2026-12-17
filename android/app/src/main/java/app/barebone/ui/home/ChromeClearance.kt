package app.barebone.ui.home

import kotlin.math.ceil

// DEVICE-UNCHECKED (home, chrome clearance): unit-tested only. Check: with gesture navigation and with 3-button
// navigation, and on a short screen (or split screen), the last row of the home list scrolls to just above the
// widget cards, recents dock and agent bar, never under them.
/**
 * Bottom clearance for the home list: the height of the native chrome drawn over the bottom of the home page
 * (widget cards, recents dock, agent bar and the bottom system bar), in dp. The list uses it as bottom content
 * padding, so its last row can scroll clear of the chrome. It used to be the `--chrome-clearance` CSS variable of
 * the HTML home canvas; CSS px and dp are the same unit, so the rounding is unchanged.
 */
internal object ChromeClearance {
    /** dp for a measured height in device px; 0 when nothing was measured yet. Rounded up so content never touches the dock. */
    fun dp(heightPx: Int, density: Float): Int =
        if (heightPx <= 0 || density <= 0f) 0 else ceil(heightPx / density - 0.01f).toInt()
}
