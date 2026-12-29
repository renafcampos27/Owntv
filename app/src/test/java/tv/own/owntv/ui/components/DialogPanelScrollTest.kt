package tv.own.owntv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `dialogPanel()` already scrolls. A second `verticalScroll` on the same panel closes the app the moment
 * the window opens, which left backups, among others, impossible to create.
 */
class DialogPanelScrollTest {
    private val second = Regex("""\.?dialogPanel\(((?:[^()]|\([^()]*\))*)\)(?:\s*\.\w+\((?:[^()]|\([^()]*\))*\))*?\s*\.verticalScroll\(""")

    @Test fun noDialogPanelScrollsTwice() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("sources not found from ${File("").absolutePath}", sources.size > 100)
        val broken = sources.flatMap { file ->
            second.findAll(file.readText()).filter { !it.groupValues[1].contains(Regex("""scroll\s*=\s*false""")) }.map { file.name }
        }
        assertEquals(emptyList<String>(), broken)
    }
}
