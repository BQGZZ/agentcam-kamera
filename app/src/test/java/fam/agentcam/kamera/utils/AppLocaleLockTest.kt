package fam.agentcam.kamera.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AppLocaleLockTest {

    @Test
    fun localeLockIsSimplifiedChineseOnly() {
        assertEquals("zh-CN", AppLocaleLock.LOCALE_TAG)
        val loc = AppLocaleLock.lockedLocale()
        assertEquals(Locale.SIMPLIFIED_CHINESE, loc)
        assertEquals("zh", loc.language)
        assertEquals("CN", loc.country)

        val parsed = Locale.forLanguageTag(AppLocaleLock.LOCALE_TAG)
        assertEquals("zh", parsed.language)
        assertEquals("CN", parsed.country)
    }
}
