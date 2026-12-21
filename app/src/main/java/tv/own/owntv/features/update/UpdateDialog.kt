package tv.own.owntv.features.update

import tv.own.owntv.core.R as CoreR

import tv.own.owntv.ui.components.longPressMenuGuard
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.koin.compose.koinInject
import kotlinx.coroutines.launch
import androidx.compose.foundation.focusable
import androidx.compose.foundation.border
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.mutableStateOf
import tv.own.owntv.R
import tv.own.owntv.core.update.UpdateManager
import tv.own.owntv.ui.components.OwnTVButton
import tv.own.owntv.ui.components.OwnTVButtonStyle
import tv.own.owntv.ui.components.OwnTVIcon
import tv.own.owntv.ui.components.OwnTVSpinner
import tv.own.owntv.ui.components.trapAllFocusExit
import tv.own.owntv.ui.components.dialogPanel
import tv.own.owntv.ui.components.modalScrim
import tv.own.owntv.ui.theme.OwnTVTheme

/** Settings shows the full version details. The automatic prompt uses the compact layout. */
@Composable
internal fun UpdateDialog(onDismiss: () -> Unit, compact: Boolean = false) {
    val manager: UpdateManager = koinInject()
    val state by manager.state.collectAsStateWithLifecycle()
    val colors = OwnTVTheme.colors
    val focus = remember { FocusRequester() }
    val settings: tv.own.owntv.core.settings.SettingsRepository = koinInject()
    val checkAtStartup by settings.updateCheckOnStart.collectAsStateWithLifecycle(false)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val confirmation = state as? UpdateManager.State.ConfirmationRequired
    LaunchedEffect(confirmation, lifecycleState) {
        if (confirmation?.automatic == false && lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            manager.confirmInstallation { lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) }
        }
    }
    val progressFocused = remember { mutableStateOf(false) }
    val progressModifier = Modifier.focusRequester(focus)
        .onFocusChanged { progressFocused.value = it.isFocused }
        .focusable()
        .border(2.dp, if (progressFocused.value) colors.primary else Color.Transparent)
        .padding(8.dp)
    val focusTarget = when (state) {
        is UpdateManager.State.Installing -> null
        else -> focus
    }
    LaunchedEffect(focusTarget, state::class) {
        if (focusTarget != null) {
            repeat(3) {
                androidx.compose.runtime.withFrameNanos { }
                if (runCatching { focusTarget.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }
    }
    val displayed = state
    val cancel: () -> Unit = { manager.cancelPendingUpdate(displayed); onDismiss() }
    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier.fillMaxSize().modalScrim().trapAllFocusExit().focusGroup().longPressMenuGuard(),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.dialogPanel(width = 680.dp, corner = 20.dp, padding = 32.dp)) {
            val heading = when {
                compact && (state is UpdateManager.State.Downloading || state is UpdateManager.State.Installing) -> R.string.app_update_in_progress
                !compact -> CoreR.string.settings_version_updates
                else -> CoreR.string.update_title
            }
            Text(stringResource(heading), style = MaterialTheme.typography.headlineSmall, color = colors.onSurface)
            if (!compact) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(CoreR.string.settings_installed_version, manager.currentVersion), style = MaterialTheme.typography.bodyMedium, color = colors.primary)
                Spacer(Modifier.height(12.dp))
                OwnTVButton(
                    stringResource(R.string.app_update_automatic_status, stringResource(if (checkAtStartup) CoreR.string.common_on else CoreR.string.common_off)),
                    onClick = { scope.launch { settings.setUpdateCheckOnStart(!checkAtStartup) } },
                    style = OwnTVButtonStyle.SECONDARY,
                )
            }
            Spacer(Modifier.height(12.dp))

            when (val s = state) {
                UpdateManager.State.Idle -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OwnTVButton(stringResource(CoreR.string.settings_close), onClick = onDismiss, style = OwnTVButtonStyle.SECONDARY)
                        OwnTVButton(stringResource(CoreR.string.settings_check_updates), onClick = { manager.check(automatic = checkAtStartup, refresh = true) }, modifier = Modifier.focusRequester(focus))
                    }
                }
                UpdateManager.State.Checking -> {
                    Row(progressModifier, verticalAlignment = Alignment.CenterVertically) {
                        OwnTVSpinner(sizeDp = 28)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(CoreR.string.update_checking), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(12.dp))
                    OwnTVButton(stringResource(CoreR.string.settings_close), onClick = onDismiss, style = OwnTVButtonStyle.SECONDARY)
                }
                UpdateManager.State.UpToDate -> {
                    Text(
                        if (!compact) stringResource(CoreR.string.settings_version_is_current) else stringResource(CoreR.string.update_latest, manager.currentVersion),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        OwnTVButton(stringResource(CoreR.string.settings_check_updates), onClick = { manager.check(automatic = checkAtStartup, refresh = true) }, modifier = Modifier.focusRequester(focus))
                        Spacer(Modifier.width(12.dp))
                        OwnTVButton(stringResource(CoreR.string.settings_close), onClick = onDismiss, style = OwnTVButtonStyle.SECONDARY)
                    }
                }
                is UpdateManager.State.Available -> {
                    Text(
                        if (!compact) stringResource(CoreR.string.settings_available_version, s.info.version) else stringResource(CoreR.string.update_available_version, s.info.version, manager.currentVersion),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurface,
                    )
                    if (!compact && s.info.notes.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(CoreR.string.update_whats_new), style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            renderReleaseNotes(s.info.notes, headingColor = colors.onSurface),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            // Cap to the screen (minus dialog chrome) so the Update/Later buttons stay reachable.
                            modifier = Modifier
                                .heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp - 260.dp).coerceIn(120.dp, 320.dp))
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OwnTVButton(stringResource(if (compact) CoreR.string.update_not_now else CoreR.string.update_later), onClick = cancel, style = OwnTVButtonStyle.SECONDARY)
                        Spacer(Modifier.weight(1f))
                        OwnTVButton(stringResource(CoreR.string.update_now), onClick = { manager.downloadAndInstall() }, icon = OwnTVIcon.DOWNLOADS, modifier = Modifier.focusRequester(focus))
                    }
                }
                is UpdateManager.State.Downloading -> {
                    Row(progressModifier, verticalAlignment = Alignment.CenterVertically) {
                        OwnTVSpinner(sizeDp = 28)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(CoreR.string.update_downloading, s.percent), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(16.dp))
                    Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerHighest)) {
                        Box(Modifier.fillMaxWidth((s.percent / 100f).coerceIn(0f, 1f)).height(8.dp).background(colors.primary))
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OwnTVButton(stringResource(CoreR.string.settings_close), onClick = onDismiss, style = OwnTVButtonStyle.SECONDARY)
                        OwnTVButton(stringResource(CoreR.string.common_cancel), onClick = cancel, style = OwnTVButtonStyle.SECONDARY)
                    }
                }
                is UpdateManager.State.Ready -> {
                    val allowed = remember(lifecycleState) { manager.canInstallPackages() }
                    Text(
                        stringResource(if (allowed) R.string.app_update_ready else R.string.app_update_permission_needed),
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.height(16.dp))
                    OwnTVButton(
                        stringResource(if (allowed) CoreR.string.update_now else R.string.app_update_open_permissions),
                        onClick = {
                            if (allowed) {
                                manager.downloadAndInstall()
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                val uri = Uri.fromParts("package", context.packageName, null)
                                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri)) }
                                    .onFailure { Toast.makeText(context, R.string.app_update_permission_needed, Toast.LENGTH_LONG).show() }
                            }
                        },
                        modifier = Modifier.focusRequester(focus),
                    )
                    OwnTVButton(stringResource(CoreR.string.update_later), onClick = cancel, style = OwnTVButtonStyle.SECONDARY)
                }
                is UpdateManager.State.Installing -> {
                    Text(stringResource(R.string.app_update_installing, s.info.version), style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant)
                }
                is UpdateManager.State.ConfirmationRequired -> {
                    Text(stringResource(R.string.app_update_confirmation), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(16.dp))
                    OwnTVButton(stringResource(R.string.app_update_continue),
                        onClick = { scope.launch { manager.confirmInstallation() } },
                        modifier = Modifier.focusRequester(focus))
                }
                is UpdateManager.State.Failed -> {
                    Text(
                        updateFailureText(s.failure),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OwnTVButton(stringResource(CoreR.string.settings_close), onClick = onDismiss, style = OwnTVButtonStyle.SECONDARY)
                        Spacer(Modifier.weight(1f))
                        OwnTVButton(stringResource(CoreR.string.update_try_again), onClick = { manager.retry(automatically = compact || checkAtStartup) }, modifier = Modifier.focusRequester(focus))
                    }
                }
            }
            if (!compact) {
                Spacer(Modifier.height(16.dp))
                Text(stringResource(CoreR.string.settings_about_license), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

/**
 * Renders the minimal release notes (from CHANGELOG_APP.md, via the GitHub release body) for the update
 * dialog. Lightweight Markdown only — enough for our bullet-only format: `### ` section headers become
 * bold heading lines, `- ` bullets become "• ", and inline `**bold**` spans render bold. Everything else
 * is shown as-is. Not a full Markdown parser.
 */
private fun renderReleaseNotes(notes: String, headingColor: Color): AnnotatedString = buildAnnotatedString {
    val lines = notes.replace("\r\n", "\n").trim().split("\n")
    lines.forEachIndexed { index, raw ->
        if (index > 0) append("\n")
        val line = raw.trimEnd()
        when {
            line.startsWith("### ") ->
                withStyle(SpanStyle(color = headingColor, fontWeight = FontWeight.Bold)) {
                    appendInline(line.removePrefix("### ").trim())
                }
            line.startsWith("## ") ->
                withStyle(SpanStyle(color = headingColor, fontWeight = FontWeight.Bold)) {
                    appendInline(line.removePrefix("## ").trim())
                }
            line.startsWith("- ") -> { append("•  "); appendInline(line.removePrefix("- ")) }
            line.startsWith("* ") -> { append("•  "); appendInline(line.removePrefix("* ")) }
            else -> appendInline(line)
        }
    }
}

/** Appends [text], turning `**bold**` spans into actual bold runs (leaves other characters untouched). */
private fun AnnotatedString.Builder.appendInline(text: String) {
    var i = 0
    while (i < text.length) {
        val start = text.indexOf("**", i)
        if (start < 0) { append(text.substring(i)); break }
        val end = text.indexOf("**", start + 2)
        if (end < 0) { append(text.substring(i)); break }
        append(text.substring(i, start))
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text.substring(start + 2, end)) }
        i = end + 2
    }
}
