package fam.agentcam.kamera.utils

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OfflineGateTest {

    @Before
    fun resetBefore() {
        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(false)
    }

    @After
    fun resetAfter() {
        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(false)
    }

    @Test
    fun blocksAllOutboundTrafficByDefault() {
        assertFalse(OfflineGate.isRequestAllowed(OfflineGate.Purpose.BYOK))
        assertFalse(OfflineGate.isRequestAllowed(OfflineGate.Purpose.MODEL_DOWNLOAD))
    }

    @Test
    fun separatesByokAndModelDownloadPermissions() {
        OfflineGate.setByokEnabled(true)
        assertTrue(OfflineGate.isRequestAllowed(OfflineGate.Purpose.BYOK))
        assertFalse(OfflineGate.isRequestAllowed(OfflineGate.Purpose.MODEL_DOWNLOAD))

        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(true)
        assertFalse(OfflineGate.isRequestAllowed(OfflineGate.Purpose.BYOK))
        assertTrue(OfflineGate.isRequestAllowed(OfflineGate.Purpose.MODEL_DOWNLOAD))
    }
}
