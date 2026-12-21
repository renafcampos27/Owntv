package tv.own.owntv.ui.images

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.*
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.koin.compose.koinInject
import tv.own.owntv.BuildConfig
import tv.own.owntv.core.database.dao.SourceDao
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

internal const val CHANNEL_LOGO_SIZE = 192

internal fun createChannelLogoRepository(context: Context, base: OkHttpClient, sources: SourceDao): ChannelLogoRepository {
    val client = base.newBuilder().dispatcher(Dispatcher().apply { maxRequests = 2; maxRequestsPerHost = 2 })
        .connectionPool(ConnectionPool(2, 30, TimeUnit.SECONDS))
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)).retryOnConnectionFailure(true)
        .callTimeout(10, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    return ChannelLogoRepository(ChannelLogoDiskCache(context.noBackupFilesDir.resolve("channel-logos")), client,
        encode = { file, mimeType -> encodeChannelLogo(context, file, mimeType) },
        appVersion = BuildConfig.VERSION_CODE, sourceById = sources::getById)
}

internal suspend fun encodeChannelLogo(context: Context, data: Any, mimeType: String? = null): ByteArray {
    val request = ImageRequest.Builder(context).data(data).size(CHANNEL_LOGO_SIZE, CHANNEL_LOGO_SIZE)
        .scale(Scale.FIT).precision(Precision.EXACT).allowHardware(false).allowRgb565(false)
        .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED).apply {
            // Content-Type can identify SVGs beyond Coil's short signature-sniffing window.
            if (mimeType?.substringBefore(';')?.trim().equals("image/svg+xml", true)) {
                decoderFactory { result, options, _ -> coil3.svg.SvgDecoder(result.source, options) }
            }
        }.build()
    val result = SingletonImageLoader.get(context).execute(request)
    if (result is ErrorResult) {
        (result.throwable as? Exception)?.let { throw it }
    }
    check(result is SuccessResult)
    val image = result.image
    val original = image.toBitmap()
    val (width, height) = logoThumbnailSize(original.width, original.height, CHANNEL_LOGO_SIZE)
    val bitmap = if (width == original.width && height == original.height) original
        else Bitmap.createScaledBitmap(original, width, height, true)
    val output = ByteArrayOutputStream()
    @Suppress("DEPRECATION")
    val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
    if (!bitmap.compress(format, 90, output)) {
        output.reset()
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
    }
    check(output.size() <= ChannelLogoDiskCache.MAX_THUMBNAIL_BYTES)
    return output.toByteArray()
}

/** The repository owns network requests; rows can also reuse an older Coil cache entry offline. */
@Composable
internal fun ChannelLogoImage(
    model: String?,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = 1f,
    playlistLogoUrl: String? = null,
    sourceId: Long? = null,
    fallback: @Composable () -> Unit = {},
) {
    val playlist = playlistLogoUrl?.trim()?.takeIf { it.isNotEmpty() }
    val url = model?.trim()?.takeIf { it.isNotEmpty() } ?: playlist
    if (url.isNullOrBlank()) { fallback(); return }
    val alternate = playlist?.takeUnless { it == url }
    key(url, alternate) {
        var primaryUnavailable by remember { mutableStateOf(false) }
        val onUnavailable: (() -> Unit)? = if (alternate != null) ({ primaryUnavailable = true }) else null
        LogoForUrl(url, contentDescription, modifier, contentScale, alpha, true, onUnavailable, sourceId) { cacheChecked ->
            if (alternate == null || !cacheChecked) fallback()
            else LogoForUrl(alternate, contentDescription, Modifier.fillMaxSize(), contentScale, alpha,
                allowDownload = primaryUnavailable, onUnavailable = null, sourceId = sourceId) { fallback() }
        }
    }
}

@Composable
private fun LogoForUrl(
    url: String,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale,
    alpha: Float,
    allowDownload: Boolean,
    onUnavailable: (() -> Unit)?,
    sourceId: Long?,
    fallback: @Composable (cacheChecked: Boolean) -> Unit,
) {
    if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
        val context = LocalContext.current
        val request = remember(context, url, allowDownload) {
            if (!allowDownload) cachedChannelLogoRequest(context, url)
            else ImageRequest.Builder(context).data(url).size(CHANNEL_LOGO_SIZE, CHANNEL_LOGO_SIZE).build()
        }
        var failed by remember(request) { mutableStateOf(false) }
        if (failed) {
            if (onUnavailable != null) SideEffect(onUnavailable)
            Box(modifier) { fallback(true) }
        } else {
            AsyncImage(model = request, contentDescription = contentDescription, modifier = modifier,
                contentScale = contentScale, alpha = alpha, onError = { failed = true })
        }
        return
    }
    PersistentChannelLogo(url, contentDescription, modifier, contentScale, alpha, allowDownload, onUnavailable, sourceId, fallback)
}

/** Never writes originals back into Coil's disk cache or creates a second network download. */
internal fun cachedChannelLogoRequest(context: Context, url: String): ImageRequest =
    ImageRequest.Builder(context).data(url).size(CHANNEL_LOGO_SIZE, CHANNEL_LOGO_SIZE)
        .scale(Scale.FIT).precision(Precision.INEXACT).allowRgb565(false).crossfade(false)
        .memoryCachePolicy(CachePolicy.READ_ONLY).diskCachePolicy(CachePolicy.READ_ONLY)
        .networkCachePolicy(CachePolicy.DISABLED).build()

@Composable
private fun PersistentChannelLogo(
    url: String,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale,
    alpha: Float,
    allowDownload: Boolean,
    onUnavailable: (() -> Unit)?,
    sourceId: Long?,
    fallback: @Composable (cacheChecked: Boolean) -> Unit,
) {
    val repository = koinInject<ChannelLogoRepository>()
    val flow = remember(url, repository, allowDownload, sourceId) { repository.observe(url, allowDownload, sourceId) }
    val state by flow.collectAsState(initial = null)
    val asset = state?.asset
    val context = LocalContext.current
    var failed by remember(asset) { mutableStateOf(false) }
    val request = remember(asset, context) {
        asset?.let {
            ImageRequest.Builder(context).data(it.file).size(CHANNEL_LOGO_SIZE, CHANNEL_LOGO_SIZE)
                .scale(Scale.FIT).precision(Precision.INEXACT).allowRgb565(false).crossfade(false).build()
        }
    }
    if (request != null && !failed) {
        AsyncImage(model = request, contentDescription = contentDescription, modifier = modifier,
            contentScale = contentScale, alpha = alpha,
            onError = { failed = true })
    } else {
        if (failed && asset != null && allowDownload) {
            LaunchedEffect(url, asset, sourceId) { repository.repair(url, asset, sourceId) }
        }
        val cachedRequest = remember(context, url) { cachedChannelLogoRequest(context, url) }
        var cacheFailed by remember(url) { mutableStateOf(false) }
        var cacheReady by remember(url) { mutableStateOf(false) }
        if (cacheFailed && (state?.unavailable == true || failed) && onUnavailable != null) SideEffect(onUnavailable)
        Box(modifier) {
            if (!cacheReady) fallback(state != null)
            if (!cacheFailed) {
                AsyncImage(model = cachedRequest, contentDescription = contentDescription, modifier = Modifier.matchParentSize(),
                    contentScale = contentScale, alpha = alpha,
                    onSuccess = { cacheReady = true }, onError = { cacheReady = false; cacheFailed = true })
            }
        }
    }
}
