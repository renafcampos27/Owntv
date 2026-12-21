package tv.own.owntv.features.live

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import tv.own.owntv.core.database.entity.ChannelEntity

class ChannelAlternativesTest {
    @Test fun reopenedVersionUsesTheEngineDeadlineBeforeSwitching() = kotlinx.coroutines.test.runTest {
        val attempts = mutableListOf<Int>()
        val retryOutcome = CompletableDeferred<Boolean>()
        val recovery = async {
            tryChannelAlternatives(1, { listOf(2) }, timeoutMs = 1,
                attempt = { candidate ->
                    attempts += candidate
                    if (candidate == 1) retryOutcome.await() else true
                },
                failed = {}, switching = {}, initialUsesEngineDeadline = true)
        }
        delay(2)
        assertEquals(listOf(1), attempts)
        retryOutcome.complete(false)
        assertTrue(recovery.await())
        assertEquals(listOf(1, 2), attempts)
    }

    @Test fun firstRefusalCancelsTheAttemptWithoutCheckingAlternatives() = runBlocking {
        val signal = ChannelAttemptSignal()
        val ticket = signal.begin(1, 1, 1)
        val recovery = launch {
            tryChannelAlternatives(1, { error("Unexpected alternative lookup") },
                attempt = {
                    awaitChannelAttempt(ticket, start = { signal.cancel() }, observeErrors = {})
                },
                failed = { error("Unexpected fallback") }, switching = {})
        }
        recovery.join()
        assertTrue(recovery.isCancelled)
    }

    @Test fun prebufferProgressReceivesFiniteOpeningAllowance() = runBlocking {
        val tried = mutableListOf<Int>()
        val result = tryChannelAlternatives(
            initial = 1,
            alternatives = { listOf(2) },
            timeoutMs = 80,
            attempt = { tried += it; delay(180); true },
            failed = {}, switching = {},
            startupProgress = { tv.own.owntv.player.LiveStartupProgress(1, 400, 100) },
        )
        assertTrue(result)
        assertEquals(listOf(1), tried)
    }

    @Test fun prebufferSilenceStillTimesOutAndMovesToAnAlternative() = runBlocking {
        val tried = mutableListOf<Int>()
        assertTrue(tryChannelAlternatives(
            initial = 1, alternatives = { listOf(2) }, timeoutMs = 80,
            attempt = { tried += it; if (it == 1) awaitCancellation(); true },
            failed = {}, switching = {},
            startupProgress = { tv.own.owntv.player.LiveStartupProgress(1, 10_000, 0) },
        ))
        assertEquals(listOf(1, 2), tried)
    }

    private fun ch(id: Long, name: String, source: Long = 1, url: String = "https://test/$id") =
        ChannelEntity(id = id, name = name, sourceId = source, categoryId = 1, streamUrl = url, remoteId = "$id")

    @Test fun qualityAndCodecLabelsAreEquivalent() {
        val names = listOf("PT: Sport TV 7", "PT: Sport TV 7 Full HD", "PT: Sport TV 7 (low)", "PT: Sport TV 7 hevc", "089. PT: Sport TV 7 HD")
        assertEquals(1, names.map(ChannelAlternatives::key).distinct().size)
        assertEquals(ChannelAlternatives.key("PT: TVI"), ChannelAlternatives.key("PT: TVI HVEC"))
    }
    @Test fun confirmedAliasesWork() {
        assertEquals(ChannelAlternatives.key("PT: Historia HD"), ChannelAlternatives.key("PT: Canal Historia"))
        assertEquals(ChannelAlternatives.key("PT: Discovery HD"), ChannelAlternatives.key("PT: Discovery Channel"))
    }
    @Test fun differentProgrammesStaySeparate() {
        for ((a,b) in listOf("PT: RTP 1" to "PT: RTP 2", "PT: CNN" to "PT: CNN Portugal", "PT: Sport TV NBA HD" to "PT: NBA HD", "PT: Mezzo" to "PT: Mezzo Live HD", "PT: RTP 1" to "BR: RTP 1")) {
            assertNotEquals(ChannelAlternatives.key(a), ChannelAlternatives.key(b))
        }
    }
    @Test fun equivalentStreamsAreSkippedAndDuplicateNamesKeepSeparateStreams() = runBlocking {
        val initial = ch(1,"PT: Da Zone 1 HD")
        val fullHd = ch(2, "PT: Da Zone 1 Full HD")
        val otherFullHd = ch(3, fullHd.name)
        val low = ch(4, "PT: Da Zone 1 Low")
        val rows = listOf(low, fullHd, otherFullHd, ch(5, initial.name, source = 2), ch(6, "PT: Da Zone 2 HD"),
            ch(7, initial.name, url = initial.streamUrl), ch(8, fullHd.name, url = fullHd.streamUrl))
        val ordered = ChannelVersionPolicy.fallbackOrder(initial, rows,
            tv.own.owntv.core.customize.SectionCustomizations(), explicitVersion = false)
        val choices = distinctChannelFallbacks(initial, ordered) { repeated ->
            assertEquals(setOf(1L, 2L, 7L, 8L), repeated.map { it.id }.toSet())
            repeated.associate { it.id to ChannelFallbackPlayback(it.streamUrl) }
        }
        assertEquals(listOf(fullHd, otherFullHd, low), choices)
    }

    @Test fun sameUrlWithDifferentPlaybackSettingsRemainsAnAlternative() = runBlocking {
        val initial = ch(1, "SIC Full HD")
        val base = ChannelFallbackPlayback(initial.streamUrl)
        val variations = listOf(
            base.copy(options = tv.own.owntv.core.settings.ChannelPlaybackOptions(softwareAudio = true)),
            base.copy(manualTs = true), base.copy(enginePin = true),
            base.copy(headers = mapOf("Referer" to "https://example.invalid/")), base.copy(drm = "other"),
            base.copy(manifest = "hls"), base.copy(directSource = "https://example.invalid/direct"),
            base.copy(audioDelayMs = 120), base.copy(zoomMode = "FIT"),
        )
        val choices = variations.mapIndexed { index, _ -> ch(index + 2L, "SIC HD", url = initial.streamUrl) }
        val keys = choices.map { it.id }.zip(variations).toMap() + (initial.id to base)
        assertEquals(choices, distinctChannelFallbacks(initial, choices) { keys })
        assertEquals(choices, distinctChannelFallbacks(initial, choices) { emptyMap() })
    }

    @Test fun distinctUrlsNeedNoPlaybackSettingsLookup() = runBlocking {
        val choices = listOf(ch(2, "SIC HD"), ch(3, "SIC Low"))
        assertEquals(choices, distinctChannelFallbacks(ch(1, "SIC Full HD"), choices) { error("Unexpected lookup") })
    }
    @Test fun successfulInitialChannelDoesNotLoadAlternatives() = runBlocking {
        assertTrue(tryChannelAlternatives(1, alternatives = { error("Unexpected lookup") }, attempt = { true }, failed = {}, switching = {}))
    }
    @Test fun timeoutSwitchesOnceAndStopsOnSuccess() = runBlocking {
        val tried = mutableListOf<Int>()
        var failures = 0
        assertTrue(tryChannelAlternatives(1, { listOf(2,3) }, timeoutMs=30,
            attempt = { tried += it; if (it==1) awaitCancellation(); true },
            failed = { failures++ }, switching = {}))
        assertEquals(listOf(1,2), tried)
        assertEquals(1, failures)
    }
    @Test fun cancellationNeverStartsAnAlternative() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val tried = mutableListOf<Int>()
        val job = launch { tryChannelAlternatives(1, { listOf(2) }, attempt = { tried += it; started.complete(Unit); awaitCancellation() }, failed = {}, switching = {}) }
        started.await()
        job.cancelAndJoin()
        assertEquals(listOf(1), tried)
    }
    @Test fun exhaustionTerminatesWithoutRepeating() = runBlocking {
        val tried = mutableListOf<Int>()
        assertFalse(tryChannelAlternatives(1, { listOf(2,3) }, attempt = { tried += it; false }, failed = {}, switching = {}))
        assertEquals(listOf(1,2,3), tried)
    }
    @Test fun providerBackoffPausesTimeoutAndAllowsSuccess() = runBlocking {
        var backingOff = true
        val tried = mutableListOf<Int>()
        val result = tryChannelAlternatives(
            initial = 1,
            alternatives = { listOf(2) },
            timeoutMs = 60,
            attempt = {
                tried += it
                delay(100)
                backingOff = false
                true
            },
            failed = {},
            switching = {},
            isBackingOff = { backingOff },
        )
        assertTrue(result)
        assertEquals(listOf(1), tried)
    }
    @Test fun providerBackoffSkipsAlternatives() = runBlocking {
        val tried = mutableListOf<Int>()
        val result = tryChannelAlternatives(
            initial = 1,
            alternatives = { listOf(2, 3) },
            timeoutMs = 20,
            attempt = { tried += it; false },
            failed = {},
            switching = {},
            isBackingOff = { true },
        )
        assertFalse(result)
        assertEquals(listOf(1), tried)
    }
    @Test fun shouldSkipAlternativeSkipsDesignatedCandidates() = runBlocking {
        val tried = mutableListOf<Int>()
        val result = tryChannelAlternatives(
            initial = 1,
            alternatives = { listOf(2, 3, 4) },
            timeoutMs = 20,
            attempt = { tried += it; it == 4 },
            failed = {},
            switching = {},
            shouldSkipAlternative = { it == 2 || it == 3 },
        )
        assertTrue(result)
        assertEquals(listOf(1, 4), tried)
    }

    @Test fun shouldSkipAlternativeDoesNotSkipInitialChannel() = runBlocking {
        val tried = mutableListOf<Int>()
        val result = tryChannelAlternatives(
            initial = 1,
            alternatives = { listOf(2) },
            timeoutMs = 20,
            attempt = { tried += it; true },
            failed = {},
            switching = {},
            shouldSkipAlternative = { it == 1 || it == 2 },
        )
        assertTrue(result)
        assertEquals(listOf(1), tried)
    }

    @Test fun backoffCeilingTimesOutWhenBackoffExceedsCeiling() = runBlocking {
        val result = runWithBackoffAwareTimeout(
            timeoutMs = 200,
            isBackingOff = { true },
            backoffRemainingMs = { 5000L },
            maxWaitCeilingMs = 80L,
            block = {
                delay(200)
                true
            },
        )
        assertFalse(result)
    }
    @Test fun scheduledHandoverWaitDoesNotSpendShortAlternativeTimeout() = runBlocking {
        var waiting = true
        val result = tryChannelAlternatives(
            initial = 1, alternatives = { emptyList<Int>() }, timeoutMs = 40,
            isWaitingForHandover = { waiting },
            attempt = { delay(180); waiting = false; true },
            failed = { error("Scheduled wait was charged as a failed attempt") }, switching = {},
        )
        assertTrue(result)
    }

    @Test fun scheduledWaitDoesNotConsumeTheOverallSafetyCeiling() = runBlocking {
        var waiting = true
        val result = runWithBackoffAwareTimeout(
            timeoutMs = 500L,
            isBackingOff = { false }, backoffRemainingMs = { 0L },
            maxWaitCeilingMs = 150L,
            isWaitingForHandover = { waiting },
        ) {
            delay(300)
            waiting = false
            delay(50)
            true
        }
        assertTrue(result)
    }

    @Test fun pauseLongerThanBothBudgetsDoesNotSwitchTheChannel() = runBlocking {
        val requested = kotlinx.coroutines.flow.MutableStateFlow(false)
        assertTrue(runWithBackoffAwareTimeout(40, null, null, maxWaitCeilingMs = 60,
            playbackRequested = { requested.value }, awaitPlaybackRequest = { requested.first { it } }) {
            delay(180); requested.value = true; delay(5); true
        })
    }
    @Test fun aCancelledChildAttemptCannotStartAFallback() = runBlocking {
        val tried = mutableListOf<Int>()
        try {
            tryChannelAlternatives(1, { listOf(2) }, timeoutMs = 500,
                playbackRequested = { true }, attempt = { tried += it; throw CancellationException("stopped") },
                failed = { error("Cancellation is not failure") }, switching = {})
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(listOf(1), tried)
    }
    @Test fun leavingWhilePausedDoesNotTryAnotherVersion() = runBlocking {
        val entered = CompletableDeferred<Unit>(); val tried = mutableListOf<Int>()
        val job = launch {
            tryChannelAlternatives(1, { listOf(2) }, timeoutMs = 40, playbackRequested = { false },
                attempt = { tried += it; entered.complete(Unit); awaitCancellation() },
                failed = { error("Cancelled owner") }, switching = {})
        }
        entered.await(); delay(80); job.cancelAndJoin(); assertEquals(listOf(1), tried)
    }

    @Test fun parkedPauseWaitsForAnEventInsteadOfPollingAndTerminalFailureStillWins() = runBlocking {
        val requested = kotlinx.coroutines.flow.MutableStateFlow(false)
        val observing = CompletableDeferred<Unit>()
        val outcome = CompletableDeferred<Boolean>()
        var reads = 0
        val result = async {
            runWithBackoffAwareTimeout(40, null, null, maxWaitCeilingMs = 60,
                playbackRequested = { reads++; requested.value },
                awaitPlaybackRequest = { observing.complete(Unit); requested.first { it } }) { outcome.await() }
        }
        observing.await(); delay(100); assertEquals(1, reads)
        outcome.complete(false); assertFalse(result.await())
    }

}
