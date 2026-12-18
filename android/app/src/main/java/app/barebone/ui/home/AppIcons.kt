package app.barebone.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun AppIcon(item: Launchable, size: Dp, modifier: Modifier = Modifier) {
    when (item) {
        is Launchable.Native -> {
            val icon = item.app.icon
            if (icon != null && item.app.mono) {
                // Alpha mask from the monochrome layer: tinted with the label colour, no tile behind it.
                Image(
                    bitmap = icon,
                    contentDescription = item.label,
                    modifier = modifier.size(size),
                    contentScale = ContentScale.Fit,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface, BlendMode.SrcIn),
                )
            } else if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = item.label,
                    modifier = modifier
                        .size(size)
                        .clip(RoundedCornerShape(size * 0.22f)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                letterBadge(item.label, size, modifier)
            }
        }
        is Launchable.Web -> {
            val icon = webIcon(item.app)
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = item.label,
                    modifier = modifier.size(size).clip(RoundedCornerShape(size * 0.22f)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                letterBadge(item.label, size, modifier)
            }
        }
    }
}

/**
 * An installed website's icon, saved at install ([app.barebone.registry.WebsiteApps.iconFile]); null when it has none.
 * A decode costs ~3.5 ms and All Apps re-enters rows while scrolling, so decoded icons are kept in [WebIconCache]
 * and a miss decodes on IO. A null result (not yet decoded, or no icon) shows the letter badge.
 */
@Composable
private fun webIcon(row: app.barebone.data.WebAppEntity): androidx.compose.ui.graphics.ImageBitmap? {
    if (row.tier != app.barebone.registry.WebsiteApps.TIER) return null
    val context = androidx.compose.ui.platform.LocalContext.current
    val file = androidx.compose.runtime.remember(row.id, row.iconUrl) {
        app.barebone.registry.WebsiteApps.iconFile(context, row.id)
    }
    val key = WebIconCache.keyFor(file)
    val cached = WebIconCache.get(key)
    val decoded by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, key) {
        if (cached == null) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WebIconCache.decode(key, file) }
    }
    return cached ?: decoded
}

/**
 * Process-wide cache of decoded website icons. Keyed by file path, last-modified time and length, so a re-saved
 * icon is decoded again. Sized by bitmap bytes (about 4 MB). android.util.LruCache is internally synchronized,
 * so IO decodes and main-thread lookups can share it.
 */
private object WebIconCache {
    private const val MAX_BYTES = 4 * 1024 * 1024

    private val cache = object : android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: androidx.compose.ui.graphics.ImageBitmap): Int =
            value.asAndroidBitmap().allocationByteCount
    }

    fun keyFor(file: java.io.File): String = "${file.path}|${file.lastModified()}|${file.length()}"

    fun get(key: String): androidx.compose.ui.graphics.ImageBitmap? = cache.get(key)

    fun decode(key: String, file: java.io.File): androidx.compose.ui.graphics.ImageBitmap? {
        val image = app.barebone.registry.SiteIcon.decode(file)?.asImageBitmap() ?: return null
        cache.put(key, image)
        return image
    }
}

@Composable
fun AppListRow(item: Launchable, showSubtitle: Boolean = true, onOpen: () -> Unit) {
    val (click, menu) = rememberShortcutClick(item, onOpen = onOpen)
    Row(
        Modifier
            .fillMaxWidth()
            .then(click)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        menu()
        AppIcon(item, 40.dp)
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(
                item.label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showSubtitle) item.subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun DockSlot(item: Launchable?, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val (click, menu) = rememberShortcutClick(item, onOpen = onOpen)
    Column(
        modifier
            .fillMaxWidth()
            .then(click)
            .padding(horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        menu()
        if (item != null) {
            AppIcon(item, 56.dp)
            Text(
                item.label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            )
        } else {
            Box(Modifier.size(56.dp))
        }
    }
}

@Composable
private fun letterBadge(label: String, size: Dp, modifier: Modifier) {
    // Neutral fill, not accent (8.1): the accent is reserved for the primary action and one active signal.
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label.take(1).uppercase(),
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}
