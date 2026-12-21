package tv.own.owntv.features.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import tv.own.owntv.R
import tv.own.owntv.core.R as CoreR
import tv.own.owntv.core.settings.SettingsRepository
import tv.own.owntv.core.update.UpdateManager
import tv.own.owntv.ui.components.OwnTVPopup
import tv.own.owntv.ui.components.popupPresence
import tv.own.owntv.ui.theme.OwnTVTheme

@Composable
internal fun AutomaticUpdateHost(modifier: Modifier = Modifier) {
    val manager: UpdateManager = koinInject()
    val settings: SettingsRepository = koinInject()
    val enabled by settings.updateCheckOnStart.collectAsStateWithLifecycle(initialValue = false)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val state by manager.state.collectAsStateWithLifecycle()
    val canInstall = remember(lifecycleState, state is UpdateManager.State.Ready) { manager.canInstallPackages() }
    val canRun by rememberUpdatedState(enabled && resumed && canInstall)
    val popupOwners by popupPresence.active.collectAsStateWithLifecycle()
    var mounted by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        mounted = true
        onDispose { mounted = false }
    }

    val available = (state as? UpdateManager.State.Available)?.takeIf { it.automatic }
    LaunchedEffect(enabled, available, resumed) {
        if (enabled && available != null && resumed) manager.downloadAutomatically()
    }

    val pendingInstall = when (val current = state) {
        is UpdateManager.State.Ready -> current.takeIf { it.automatic }
        is UpdateManager.State.ConfirmationRequired -> current.takeIf { it.automatic }
        else -> null
    }
    LaunchedEffect(enabled, pendingInstall, resumed, canInstall) {
        if (pendingInstall == null) return@LaunchedEffect
        val stillForeground = { mounted && canRun && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        while (stillForeground() && manager.state.value == pendingInstall) {
            if (!manager.isRecordingProtected()) {
                if (pendingInstall is UpdateManager.State.ConfirmationRequired) {
                    manager.confirmInstallation(stillForeground)
                } else {
                    manager.downloadAndInstall(stillForeground)
                }
            }
            delay(5_000)
        }
    }

    if (!enabled || !resumed || popupOwners.isNotEmpty()) return
    when (val current = state) {
        is UpdateManager.State.Downloading -> if (current.automatic) {
            UpdateProgress(stringResource(CoreR.string.update_downloading, current.percent), modifier)
        }
        is UpdateManager.State.Installing -> if (current.automatic) {
            UpdateProgress(stringResource(R.string.app_update_installing, current.info.version), modifier)
        }
        else -> {
            val needsAttention = when (current) {
                is UpdateManager.State.Ready -> current.automatic && !canInstall
                is UpdateManager.State.Failed -> current.automatic && current.retryInfo != null
                else -> false
            }
            var dismissed by remember(current) { mutableStateOf(false) }
            if (needsAttention && !dismissed) {
                val close = { dismissed = true }
                OwnTVPopup(onDismissRequest = close, fontScale = 1f, automaticPrompt = true) {
                    UpdateDialog(onDismiss = close, compact = true)
                }
            }
        }
    }
}

@Composable
private fun UpdateProgress(detail: String, modifier: Modifier) {
    val colors = OwnTVTheme.colors
    Column(
        modifier = modifier.padding(20.dp)
            .background(colors.surfaceContainerHighest, RoundedCornerShape(12.dp))
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.app_update_in_progress), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}
