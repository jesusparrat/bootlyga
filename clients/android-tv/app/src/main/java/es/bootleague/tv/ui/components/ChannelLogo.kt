package es.bootleague.tv.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import es.bootleague.tv.gateway.GatewayClient
import es.bootleague.tv.runSuspendCatchingSuspend
import es.bootleague.tv.ui.theme.BootLeagueThemeTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

object ChannelLogoCache {
    private const val MAX_ENTRIES = 64
    private val bitmaps = object : LruCache<String, ImageBitmap>(MAX_ENTRIES) {}
    private val failedKeys = linkedSetOf<String>()

    @Synchronized
    fun get(key: String): ImageBitmap? = bitmaps.get(key)

    @Synchronized
    fun isKnownFailure(key: String): Boolean = failedKeys.contains(key)

    @Synchronized
    fun put(key: String, bitmap: ImageBitmap) {
        failedKeys.remove(key)
        bitmaps.put(key, bitmap)
    }

    @Synchronized
    fun markFailed(key: String) {
        if (failedKeys.size >= MAX_ENTRIES * 2) {
            failedKeys.iterator().let {
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
        }
        failedKeys.add(key)
    }

    @Synchronized
    fun clear() {
        bitmaps.evictAll()
        failedKeys.clear()
    }

    fun cacheKey(baseUrl: String, logoUrl: String): String = "${baseUrl.trimEnd('/')}|${logoUrl.trim()}"

    fun channelInitials(name: String): String {
        val parts = name.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "?"
        if (parts.size == 1) {
            val clean = parts[0].filter { it.isLetterOrDigit() }
            return (clean.ifEmpty { parts[0] }).take(2).uppercase(Locale.ROOT)
        }
        val first = parts[0].firstOrNull { it.isLetterOrDigit() } ?: parts[0].first()
        val second = parts[1].firstOrNull { it.isLetterOrDigit() } ?: parts[1].first()
        return "$first$second".uppercase(Locale.ROOT)
    }
}

@Composable
fun ChannelLogo(
    channelName: String,
    logoUrl: String?,
    client: GatewayClient?,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    val palette = BootLeagueThemeTokens.palette
    val cleanUrl = logoUrl?.trim().orEmpty()
    val cacheKey = if (client != null && cleanUrl.isNotEmpty()) {
        ChannelLogoCache.cacheKey(client.baseUrl, cleanUrl)
    } else {
        null
    }

    var bitmap by remember(cacheKey) {
        mutableStateOf(cacheKey?.let { ChannelLogoCache.get(it) })
    }

    LaunchedEffect(cacheKey) {
        if (cacheKey == null || client == null) {
            bitmap = null
            return@LaunchedEffect
        }
        ChannelLogoCache.get(cacheKey)?.let { cached ->
            bitmap = cached
            return@LaunchedEffect
        }
        if (ChannelLogoCache.isKnownFailure(cacheKey)) {
            bitmap = null
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.IO) {
            runSuspendCatchingSuspend {
                val bytes = client.fetchLogoBytes(cleanUrl) ?: return@runSuspendCatchingSuspend null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
        if (decoded != null) {
            ChannelLogoCache.put(cacheKey, decoded)
            bitmap = decoded
        } else {
            ChannelLogoCache.markFailed(cacheKey)
            bitmap = null
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(TvShape)
            .background(palette.surface)
            .border(1.dp, palette.lineStrong, TvShape)
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = channelName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = ChannelLogoCache.channelInitials(channelName),
                style = MaterialTheme.typography.labelLarge,
                color = palette.ink2,
                maxLines = 1,
            )
        }
    }
}
