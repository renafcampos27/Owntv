package tv.own.owntv.features.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.own.owntv.core.database.entity.SourceEntity
import tv.own.owntv.core.model.SourceType

class SourceExpiryTest {
    private val source = SourceEntity(id = 1, name = "Fixture", type = SourceType.XTREAM,
        url = "https://example.test", username = "original", password = "fixture")

    @Test fun connectionEditsInvalidateTheDateUnderTheSameSourceId() {
        val dates = mapOf(source.expiryKey() to "old expiry")
        assertNull(dates[source.copy(username = "new").expiryKey()])
        assertNull(dates[source.copy(password = "new").expiryKey()])
        assertNull(dates[source.copy(url = "https://other.example.test").expiryKey()])
    }

    @Test fun renamesAndEpgChangesKeepTheCachedDate() {
        assertEquals(source.expiryKey(), source.copy(name = "Renamed", epgUrl = "https://example.test/guide").expiryKey())
        assertNotEquals(source.expiryKey(), source.copy(id = 2).expiryKey())
    }
}
