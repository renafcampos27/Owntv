package tv.own.owntv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class PopupLayoutTest {
    @Test fun televisionPopupsMatchTheInterfaceScale() {
        assertEquals(1f, popupBaseScale(), 0f)
        assertEquals(480f, popupPanelWidth(480f, null), 0f)
    }
}
