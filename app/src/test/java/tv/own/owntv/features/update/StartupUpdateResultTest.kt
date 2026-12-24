package tv.own.owntv.features.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import tv.own.owntv.core.update.UpdateManager.*

class StartupUpdateResultTest {
    private fun outcome(end: State) = run {
        var done: Boolean? = null
        runTest {
            val state = MutableStateFlow<State>(State.Idle)
            done = checkCompleted(state) { state.value = State.Checking; launch { delay(5_000); state.value = end } }
        }
        done
    }
    @Test fun `no network at launch does not count as a check`() = assertEquals(false, outcome(State.Failed(Failure.CheckNetwork)))
    @Test fun `an answer counts`() {
        assertEquals(true, outcome(State.UpToDate))
        assertEquals(true, outcome(State.Available(UpdateInfo("999", "", "https://example.com/a.apk"), true)))
    }
    @Test fun `a vetoed or running check does not count`() = runTest {
        assertFalse(checkCompleted(MutableStateFlow(State.Idle)) {})
        assertFalse(checkCompleted(MutableStateFlow(State.Checking)) { fail() })
    }
}
