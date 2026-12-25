package tv.own.owntv.features.shell

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver

/** New in every process, so state saved by one that Android has since closed can be recognised. */
private val currentProcess = java.util.UUID.randomUUID().toString()

/**
 * Keeps a value across Activity recreation but not across the death of the process.
 *
 * An open player is only true while its engines live. Restored into a new process it showed "loading"
 * for ever: nothing was playing, and the startup channel was skipped because a player already seemed
 * to be open.
 */
internal fun <T> sameProcessSaver(
    fresh: T,
    encode: (T) -> String,
    decode: (String) -> T,
    process: String = currentProcess,
): Saver<MutableState<T>, List<String>> = Saver(
    save = { listOf(process, encode(it.value)) },
    restore = { (savedBy, text) ->
        mutableStateOf(if (savedBy == process) runCatching { decode(text) }.getOrDefault(fresh) else fresh)
    },
)
