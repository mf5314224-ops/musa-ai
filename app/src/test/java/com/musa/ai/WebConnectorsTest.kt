package com.musa.ai

import com.musa.ai.connectors.WebConnectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebConnectorsTest {
    @Test fun weatherQueryParses() {
        val q = WebConnectors.parseQuery("الطقس في القاهرة")
        assertTrue(q is WebConnectors.Query.Weather)
        assertEquals("القاهرة", (q as WebConnectors.Query.Weather).city)
    }
    @Test fun wikipediaQueryParses() {
        val q = WebConnectors.parseQuery("ويكيبيديا الأهرامات")
        assertTrue(q is WebConnectors.Query.Wikipedia)
    }
    @Test fun plainChatIsNotConnector() {
        assertNull(WebConnectors.parseQuery("اهلا"))
        assertNull(WebConnectors.parseQuery("اكتب قصيدة قصيرة"))
    }
    @Test fun weatherCodesArabic() {
        assertEquals("السماء صافية", WebConnectors.weatherCodeAr(0))
        assertEquals("مطر", WebConnectors.weatherCodeAr(63))
    }
}
