package tv.own.owntv.features.update

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tv.own.owntv.BuildConfig
import tv.own.owntv.R
import tv.own.owntv.ui.theme.OwnTVTheme

internal const val UPDATE_NOTICE_DURATION_MS = 2_000L

internal fun shouldAnnounceInstalledUpdate(version: Int, previouslySeen: Int?, firstInstallMs: Long, lastUpdateMs: Long): Boolean =
    if (previouslySeen == null) lastUpdateMs > firstInstallMs else version > previouslySeen

/** Once per installed package version, without a dialog window or a focus target. */
@Composable
internal fun InstalledUpdateNotice(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val accessibility = LocalAccessibilityManager.current
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val prefs = withContext(Dispatchers.IO) {
            context.getSharedPreferences("installed_update_notice", Context.MODE_PRIVATE)
        }
        val previous = prefs.getInt("last_seen_version", 0).takeIf { it > 0 }
        val version = BuildConfig.VERSION_CODE
        if (previous != null && previous >= version) return@LaunchedEffect
        val installed = if (previous == null) withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        } else null
        if (previous == null && installed == null) return@LaunchedEffect
        val announce = shouldAnnounceInstalledUpdate(version, previous, installed?.firstInstallTime ?: 0L,
            installed?.lastUpdateTime ?: 0L)
        if (announce) {
            visible = true
            withFrameNanos { }
        }
        prefs.edit().putInt("last_seen_version", version).apply()
        if (announce) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(UPDATE_NOTICE_DURATION_MS, containsText = true)
                ?: UPDATE_NOTICE_DURATION_MS)
            visible = false
        }
    }

    if (visible) {
        val colors = OwnTVTheme.colors
        val shape = RoundedCornerShape(18.dp)
        Column(
            modifier.widthIn(max = 520.dp)
                .background(colors.surfaceContainerHigh, shape)
                .border(1.dp, colors.primary, shape)
                .padding(horizontal = 32.dp, vertical = 20.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.app_update_success), style = MaterialTheme.typography.headlineMedium,
                color = colors.onSurface, textAlign = TextAlign.Center)
            Text(stringResource(R.string.app_update_success_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
        }
    }
}
