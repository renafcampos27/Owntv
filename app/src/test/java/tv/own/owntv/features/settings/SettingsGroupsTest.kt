package tv.own.owntv.features.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsGroupsTest {

    private val source by lazy {
        File("src/main/java/tv/own/owntv/features/shell/components/SettingsScreen.kt").readText().replace("\r\n", "\n")
    }

    /** Every row the settings screen declares, by the key it is grouped under. */
    private val declaredRows by lazy {
        val from = source.indexOf("val rootItems")
        val block = source.substring(from, source.indexOf("val groupDefinitions", from))
        Regex("""RootRow\(\s*(?:tabRowKey\(SettingsTab\.([A-Z_]+)\)|"([a-z_]+)")""").findAll(block)
            .map { m -> m.groupValues[1].takeIf { it.isNotEmpty() }?.let { "tab_$it" } ?: m.groupValues[2] }
            .toList()
    }

    @Test
    fun `every settings row belongs to exactly one group`() {
        assertTrue("could not read the rows", declaredRows.size > 25)
        val assigned = SettingsGroup.entries.flatMap { it.rows }
        assertEquals("a row is in two groups", assigned.size, assigned.toSet().size)
        assertEquals(declaredRows.sorted(), assigned.sorted())
    }

    @Test
    fun `an unassigned row stays reachable`() {
        assertEquals(SettingsGroup.SYSTEM, SettingsGroup.of("something_new"))
    }

    @Test
    fun `search and More name the groups that exist`() {
        val search = source.substring(source.indexOf("val searchResults"), source.indexOf("val catalogueEntries"))
        val more = File("src/main/java/tv/own/owntv/features/more/MoreScreen.kt").readText()
        val old = Regex("""CoreR\.string\.(settings_group_(?!data)\w+)""")
        assertEquals(emptyList<String>(), (old.findAll(search) + old.findAll(more)).map { it.value }.toList())
    }
}
