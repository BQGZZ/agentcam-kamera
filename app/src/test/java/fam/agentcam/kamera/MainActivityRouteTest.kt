package fam.agentcam.kamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainActivityRouteTest {

    @Test
    fun sanitizeExternalRouteAcceptsOnlyKnownRoutes() {
        assertEquals(Routes.CAMERA, sanitizeExternalRoute("camera"))
        assertEquals(Routes.SETTINGS, sanitizeExternalRoute("settings"))
        assertEquals(Routes.STUDIO, sanitizeExternalRoute("studio"))
        assertNull(sanitizeExternalRoute(null))
        assertNull(sanitizeExternalRoute(""))
        assertNull(sanitizeExternalRoute("evil_route"))
        assertNull(sanitizeExternalRoute("STUDIO"))
    }
}
