package tv.own.owntv.features.live

import tv.own.owntv.core.R as CoreR

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import tv.own.owntv.R
import tv.own.owntv.ui.components.OwnTVButton
import tv.own.owntv.ui.components.OwnTVButtonStyle
import tv.own.owntv.ui.components.dialogPanel
import tv.own.owntv.ui.components.modalScrim
import tv.own.owntv.ui.components.trapAllFocusExit
import tv.own.owntv.ui.theme.OwnTVTheme

/** A question about a replay, put over the player. */
internal sealed interface ReplayPrompt {
    val channelName: String

    /** It was left part of the way through. */
    data class Resume(
        override val channelName: String, val title: String, val elapsedMs: Long,
        val resume: () -> Unit, val restart: () -> Unit,
    ) : ReplayPrompt

    /** It played out and nothing follows by itself. [nextTitle] is null where the guide ends. */
    data class Ended(
        override val channelName: String, val nextTitle: String?, val next: () -> Unit, val live: () -> Unit,
    ) : ReplayPrompt
}

@Composable
internal fun ReplayPromptDialog(prompt: ReplayPrompt, onDone: () -> Unit, onDismiss: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(prompt) { kotlinx.coroutines.delay(60); runCatching { focus.requestFocus() } }
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val colors = OwnTVTheme.colors
    tv.own.owntv.ui.components.OwnTVPopup(onDismissRequest = onDismiss) {
        Box(Modifier.fillMaxSize().modalScrim().trapAllFocusExit().focusGroup(), contentAlignment = Alignment.Center) {
            Column(Modifier.dialogPanel(width = 460.dp, corner = 16.dp, padding = 18.dp, scroll = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(prompt.channelName, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                when (prompt) {
                    is ReplayPrompt.Resume -> {
                        Text(prompt.title, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(R.string.programme_resume_title), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        val at = tv.own.owntv.ui.components.formatTimestamp(LocalContext.current.resources, prompt.elapsedMs)
                        OwnTVButton(stringResource(CoreR.string.content_resume_at, at), onClick = { onDone(); prompt.resume() }, modifier = Modifier.focusRequester(focus))
                        OwnTVButton(stringResource(CoreR.string.common_start_over), onClick = { onDone(); prompt.restart() }, style = OwnTVButtonStyle.SECONDARY)
                    }
                    is ReplayPrompt.Ended -> {
                        Text(stringResource(R.string.programme_ended), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        if (prompt.nextTitle != null) OwnTVButton(stringResource(R.string.programme_watch_next, prompt.nextTitle),
                            onClick = { onDone(); prompt.next() }, modifier = Modifier.focusRequester(focus))
                        OwnTVButton(stringResource(CoreR.string.catchup_return_live), onClick = { onDone(); prompt.live() },
                            style = if (prompt.nextTitle == null) OwnTVButtonStyle.PRIMARY else OwnTVButtonStyle.SECONDARY,
                            modifier = if (prompt.nextTitle == null) Modifier.focusRequester(focus) else Modifier)
                        OwnTVButton(stringResource(CoreR.string.content_close), onClick = onDismiss, style = OwnTVButtonStyle.SECONDARY)
                    }
                }
            }
        }
    }
}
