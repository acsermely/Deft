package app.barebone.ui.host

/** System bar contrast for a website's own colour. */
object SiteChrome {
    /** Dark icons ("light bars") over a colour whose relative luminance is above the midpoint of black and white text contrast. */
    fun lightBars(luminance: Float): Boolean = luminance > 0.179f
}
