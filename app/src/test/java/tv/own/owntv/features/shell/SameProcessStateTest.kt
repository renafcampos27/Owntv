package tv.own.owntv.features.shell

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

class SameProcessStateTest {
    private enum class Mode { NONE, FULLSCREEN }
    private fun saver(process: String) = sameProcessSaver(Mode.NONE, Mode::name, Mode::valueOf, process)
    private fun Saver<MutableState<Mode>, List<String>>.saved(mode: Mode) =
        with(this) { SaverScope { true }.save(mutableStateOf(mode)) }!!

    @Test fun recreatingTheActivityKeepsTheOpenPlayer() =
        assertEquals(Mode.FULLSCREEN, saver("a").restore(saver("a").saved(Mode.FULLSCREEN))!!.value)

    @Test fun aNewProcessStartsWithoutAPlayer() =
        assertEquals(Mode.NONE, saver("b").restore(saver("a").saved(Mode.FULLSCREEN))!!.value)

    @Test fun anUnknownValueFallsBackToFresh() =
        assertEquals(Mode.NONE, saver("a").restore(listOf("a", "REMOVED"))!!.value)
}
