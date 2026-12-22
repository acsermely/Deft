package app.barebone.webview

import android.app.Activity
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Gives a web page only the space above the on-screen keyboard, as a native app's content gets. Left alone, the page
 * keeps its full height and is pushed up until the field in use shows, which takes its top bar off the screen. A
 * smaller page lays itself out again (`100dvh`, the window's `resize` event), so its bars stay in place, whatever its
 * viewport meta says. The activity's window needs `adjustResize`.
 */
object KeyboardSpace {
    fun apply(activity: Activity) {
        val content = activity.findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            // Before Android 15 the system's own frame may have made room already; what arrives here is what is left.
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (view.paddingBottom != keyboard) view.setPadding(0, 0, 0, keyboard)
            if (keyboard == 0) insets else aboveKeyboard(insets)
        }
    }

    /** What the page may still be told: it no longer reaches the keyboard, nor the navigation bar below it. */
    private fun aboveKeyboard(insets: WindowInsetsCompat): WindowInsetsCompat {
        val builder = WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
        for (type in listOf(
            WindowInsetsCompat.Type.navigationBars(),
            WindowInsetsCompat.Type.tappableElement(),
            WindowInsetsCompat.Type.mandatorySystemGestures(),
            WindowInsetsCompat.Type.systemGestures(),
            WindowInsetsCompat.Type.displayCutout(),
        )) {
            val i = insets.getInsets(type)
            builder.setInsets(type, Insets.of(i.left, i.top, i.right, 0))
        }
        return builder.build()
    }
}
