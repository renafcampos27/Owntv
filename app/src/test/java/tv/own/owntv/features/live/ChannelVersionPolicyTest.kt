package tv.own.owntv.features.live

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import tv.own.owntv.core.customize.SectionCustomizations
import tv.own.owntv.core.database.entity.ChannelEntity

class ChannelVersionPolicyTest {
    private fun row(id: Long, name: String, source: Long = 1) = ChannelEntity(id = id,
        sourceId = source, remoteId = id.toString(), name = name, streamUrl = "https://example.invalid/$id")
    private val automatic = SectionCustomizations(prioritizeChannelVersions = true, groupChannelVersions = true)

    @Test fun automaticHdCanReachFullHdAfterFormatExhaustionButExplicitHdCannot() = kotlinx.coroutines.test.runTest {
        val hd = row(1, "SIC HD")
        val full = row(2, "SIC Full HD")
        val policy = automatic.copy(prioritizeChannelVersions = false)
        for (explicit in listOf(false, true)) {
            val attempts = mutableListOf<Long>()
            val opened = tryChannelAlternatives(
                initial = hd,
                alternatives = { ChannelVersionPolicy.fallbackOrder(hd, listOf(hd, full), policy, explicit) },
                timeoutMs = 1,
                initialUsesEngineDeadline = true,
                usesEngineDeadline = { true },
                attempt = {
                    attempts += it.id
                    kotlinx.coroutines.delay(25_000)
                    it == full
                },
                failed = {}, switching = {},
            )
            assertEquals(!explicit, opened)
            assertEquals(if (explicit) listOf(1L) else listOf(1L, 2L), attempts)
        }
    }

    @Test fun explicitHevcOnlyFallsForwardAndHqFollowsHd() {
        val rows = listOf(row(1, "SIC Low"), row(2, "SIC"), row(3, "SIC HQ"),
            row(4, "SIC HD"), row(5, "SIC HEVC"), row(6, "SIC Full HD"))
        assertEquals(listOf(4L, 3L, 2L, 1L), ChannelVersionPolicy.fallbackOrder(rows[4], rows, automatic, explicitVersion = true).map { it.id })
        assertTrue(ChannelVersionPolicy.fallbackOrder(rows[0], rows, automatic, explicitVersion = true).isEmpty())
        assertEquals(listOf(3L, 2L, 1L), ChannelVersionPolicy.fallbackOrder(rows[3], rows,
            automatic.copy(prioritizeChannelVersions = false), explicitVersion = true).map { it.id })
    }

    @Test fun explicitSelectionRespectsManualOrderAndExcludesHiddenForeignAndDuplicateStreams() = runBlocking {
        val selected = row(1, "SIC HEVC")
        val hd = row(2, "SIC HD")
        val low = row(3, "SIC Low")
        val settings = automatic.copy(channelVersionOrders = mapOf(ChannelVersionPolicy.groupKey(selected) to "[\"3\",\"1\",\"2\"]"))
        val rows = listOf(selected, hd, low, row(4, "SIC" ).copy(streamUrl = selected.streamUrl),
            row(5, "SIC Low", 2), row(6, "RTP 1 Low"))
        suspend fun fallbacks(policy: SectionCustomizations): List<ChannelEntity> {
            val ordered = ChannelVersionPolicy.fallbackOrder(selected, rows, policy, explicitVersion = true)
            return distinctChannelFallbacks(selected, ordered) { repeats ->
                repeats.associate { it.id to ChannelFallbackPlayback(it.streamUrl) }
            }
        }
        assertEquals(listOf(hd), fallbacks(settings))
        assertTrue(fallbacks(settings.copy(hiddenItems = mapOf("1:2" to hd.name))).isEmpty())
    }

    @Test fun nonExplicitFallbackKeepsLegacyOrderWithAnUnrelatedManualAssociation() {
        val selected = row(1, "SIC Full HD")
        val hd = row(2, "SIC HD")
        val hevc = row(3, "SIC HEVC")
        val low = row(4, "SIC Low")
        val rows = listOf(low, hd, hevc, selected)
        val withoutPriority = automatic.copy(prioritizeChannelVersions = false)
        val unrelatedAssociation = withoutPriority.copy(channelVersionGroups = mapOf("1:99" to "1:rtp 1"))
        for (settings in listOf(withoutPriority, unrelatedAssociation)) {
            assertEquals(listOf(hd, hevc, low), ChannelVersionPolicy.fallbackOrder(selected, rows, settings, explicitVersion = false))
        }
    }

    @Test fun nonExplicitFallbackIncludesAliasesInTheSelectedGroupAndAppliesItsManualOrder() {
        val selected = row(1, "SIC Full HD")
        val hd = row(2, "SIC HD")
        val alias = row(3, "Entertainment Low")
        val group = ChannelVersionPolicy.groupKey(selected)
        val settings = automatic.copy(channelVersionGroups = mapOf("1:3" to group),
            channelVersionOrders = mapOf(group to "[\"3\",\"2\"]"))
        val rows = listOf(selected, hd, alias, row(4, "SIC HEVC", 2))
        assertEquals(listOf(alias, hd), ChannelVersionPolicy.fallbackOrder(selected, rows, settings, explicitVersion = false))
        assertEquals(listOf(hd), ChannelVersionPolicy.fallbackOrder(selected, rows,
            settings.copy(hiddenItems = mapOf("1:3" to alias.name)), explicitVersion = false))
    }

    @Test fun hiddenVersionsLeaveBothPriorityAndGroupedRowsButKeepTheirSavedPosition() {
        val rows = listOf(row(1, "SIC Full HD"), row(2, "SIC HD"))
        val settings = automatic.copy(hiddenItems = mapOf("1:1" to "SIC Full HD"),
            channelVersionOrders = mapOf(ChannelVersionPolicy.groupKey(rows.first()) to "[\"1\",\"2\"]"))
        assertEquals(listOf(rows[1]), ChannelVersionPolicy.ordered(rows, settings))
        assertEquals(listOf(rows[1]), ChannelVersionPolicy.grouped(rows, settings))
        assertEquals(rows, ChannelVersionPolicy.ordered(rows, settings.copy(hiddenItems = emptyMap())))
        assertTrue(ChannelVersionPolicy.grouped(rows, settings.copy(hiddenItems = mapOf("1:1" to "", "1:2" to ""))).isEmpty())
    }

    @Test fun userOrderAndCombinedSuffixesAreRespected() {
        val rows = listOf(row(1, "PT: RTP 1 Low"), row(2, "PT: RTP 1"), row(3, "PT: RTP 1 HD"),
            row(4, "PT: RTP 1 hvec"), row(5, "PT: RTP 1 Full HD HEVC"))
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), ChannelVersionPolicy.ordered(rows, automatic).map { it.id })
        assertEquals(1, rows.map(ChannelVersionPolicy::groupKey).distinct().size)
    }

    @Test fun manualOrderSurvivesNewLocalIdsAndMissingHiddenVersions() {
        val first = row(1, "SIC HD")
        val settings = automatic.copy(channelVersionOrders = mapOf(ChannelVersionPolicy.groupKey(first) to JSONArray(listOf("2", "1")).toString()))
        val replacement = first.copy(id = 999)
        assertEquals(listOf("2", "1"), ChannelVersionPolicy.ordered(listOf(replacement, row(2, "SIC Low")), settings).map { it.remoteId })
        assertEquals(listOf(replacement), ChannelVersionPolicy.ordered(listOf(replacement), settings))
    }

    @Test fun groupsNeverCrossSourcesCountryOrChannelNumber() {
        val rows = listOf(row(1, "PT: RTP 1 HD"), row(2, "PT: RTP 1"), row(3, "PT: RTP 2 HD"),
            row(4, "BR: RTP 1"), row(5, "PT: RTP 1", 2))
        assertEquals(4, ChannelVersionPolicy.grouped(rows, automatic).size)
        assertEquals(rows, ChannelVersionPolicy.grouped(rows, automatic.copy(groupChannelVersions = false)))
    }

    @Test fun disabledPriorityPreservesExistingOrderDespiteSavedManualOrder() {
        val rows = listOf(row(1, "SIC Low"), row(2, "SIC Full HD"))
        val settings = automatic.copy(prioritizeChannelVersions = false,
            channelVersionOrders = mapOf(ChannelVersionPolicy.groupKey(rows.first()) to "[\"2\",\"1\"]"))
        assertEquals(rows, ChannelVersionPolicy.ordered(rows, settings))
    }

    @Test fun manualAssociationGroupsDifferentNamesAndSurvivesNewDatabaseIds() {
        val owner = row(1, "SIC HD")
        val candidate = row(2, "Portugal Entertainment HEVC")
        val group = ChannelVersionPolicy.groupKey(owner)
        val config = automatic.copy(channelVersionGroups = mapOf("1:2" to group),
            channelVersionOrders = mapOf(group to "[\"2\",\"1\"]"))
        assertEquals(group, ChannelVersionPolicy.groupKey(candidate.copy(id = 999), config))
        assertEquals(listOf(candidate), ChannelVersionPolicy.grouped(listOf(owner, candidate), config))
        assertEquals(listOf(owner), ChannelVersionPolicy.grouped(listOf(owner, candidate), config.copy(hiddenItems = mapOf("1:2" to candidate.name))))
    }

    @Test fun invalidManualAssociationCannotCrossPlaylistOrEraseGroupIdentity() {
        val owner = row(1, "SIC HD")
        for (group in listOf("2:sic", "1:", "1:   ")) {
            assertEquals(ChannelVersionPolicy.groupKey(owner), ChannelVersionPolicy.groupKey(owner,
                automatic.copy(channelVersionGroups = mapOf("1:1" to group))))
        }
    }
}
