package fam.agentcam.kamera.camera

import android.hardware.camera2.CameraCharacteristics
import android.util.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedZoomCoordinatorTest {

    private fun nubiaZ70uCameras(logicalSupportsWide: Boolean): List<CameraInfo> {
        val uw = CameraInfo(
            cameraId = "2",
            lensFacing = CameraCharacteristics.LENS_FACING_BACK,
            lensType = LensType.BACK_ULTRA_WIDE,
            physicalCameraIds = emptyList(),
            isoRange = Range(50, 6400),
            exposureTimeRange = Range(100_000L, 1_000_000_000L),
            exposureCompensationRange = Range(-24, 24),
            exposureCompensationStep = 1f / 3f,
            maxZoom = 4f,
            minZoom = 1f,
            sensorOrientation = 90,
            activeArraySize = null,
            focalLength = 2.0f,
            focalLength35mmEquivalent = 18f,
            intrinsicZoomRatio = 0.51f,
        )
        val main = CameraInfo(
            cameraId = "0",
            lensFacing = CameraCharacteristics.LENS_FACING_BACK,
            lensType = LensType.BACK_MAIN,
            physicalCameraIds = if (logicalSupportsWide) listOf("2", "0", "4") else emptyList(),
            isoRange = Range(50, 12800),
            exposureTimeRange = Range(100_000L, 1_000_000_000L),
            exposureCompensationRange = Range(-24, 24),
            exposureCompensationStep = 1f / 3f,
            maxZoom = 10f,
            minZoom = if (logicalSupportsWide) 0.5f else 1f,
            sensorOrientation = 90,
            activeArraySize = null,
            focalLength = 6.2f,
            focalLength35mmEquivalent = 35f,
            intrinsicZoomRatio = 1.0f,
        )
        val tele = CameraInfo(
            cameraId = "4",
            lensFacing = CameraCharacteristics.LENS_FACING_BACK,
            lensType = LensType.BACK_TELEPHOTO,
            physicalCameraIds = emptyList(),
            isoRange = Range(50, 6400),
            exposureTimeRange = Range(100_000L, 1_000_000_000L),
            exposureCompensationRange = Range(-24, 24),
            exposureCompensationStep = 1f / 3f,
            maxZoom = 6f,
            minZoom = 1f,
            sensorOrientation = 90,
            activeArraySize = null,
            focalLength = 15.0f,
            focalLength35mmEquivalent = 85f,
            intrinsicZoomRatio = 2.43f,
        )
        return listOf(uw, main, tele)
    }

    @Test
    fun logicalMultiCameraStaysInSingleSessionWhenPreferred() {
        val cameras = nubiaZ70uCameras(logicalSupportsWide = true)
        val main = cameras[1]

        val wideRes = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = 0.51f,
            cameras = cameras,
            currentCamera = main,
            preferSingleLogicalSession = true,
        )
        assertNotNull(wideRes)
        assertEquals("0", wideRes!!.targetCamera.cameraId)
        assertFalse(wideRes.requiresCameraSwitch)
        assertEquals(UnifiedZoomStrategy.LOGICAL_SINGLE_SESSION, wideRes.strategy)
        assertEquals(0.51f, wideRes.localZoomRatio, 0.01f)

        val teleRes = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = 2.43f,
            cameras = cameras,
            currentCamera = main,
            preferSingleLogicalSession = true,
        )
        assertNotNull(teleRes)
        assertEquals("0", teleRes!!.targetCamera.cameraId)
        assertFalse(teleRes.requiresCameraSwitch)
        assertEquals(2.43f, teleRes.localZoomRatio, 0.01f)
    }

    @Test
    fun rawModePerformsSeamlessPhysicalHandoffAcross18_35_85mm() {
        val cameras = nubiaZ70uCameras(logicalSupportsWide = false)
        val main = cameras[1]

        // Pinch out to 18mm -> automatically picks ultra-wide sensor "2" at local 1.0x
        val uwRes = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = 0.51f,
            cameras = cameras,
            currentCamera = main,
            preferSingleLogicalSession = false,
        )!!
        assertEquals("2", uwRes.targetCamera.cameraId)
        assertTrue(uwRes.requiresCameraSwitch)
        assertEquals(1.0f, uwRes.localZoomRatio, 0.05f)
        assertEquals(UnifiedZoomStrategy.SEAMLESS_AUTO_HANDOFF, uwRes.strategy)

        // Pinch in to 3.65x (~128mm) -> automatically hands off to 85mm tele sensor "4" at local 1.5x
        val teleRes = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = 3.645f,
            cameras = cameras,
            currentCamera = main,
            preferSingleLogicalSession = false,
        )!!
        assertEquals("4", teleRes.targetCamera.cameraId)
        assertTrue(teleRes.requiresCameraSwitch)
        assertEquals(1.5f, teleRes.localZoomRatio, 0.05f)
    }

    @Test
    fun buildsExpectedFocalAnchorsForNubiaZ70Ultra() {
        val anchors = UnifiedZoomCoordinator.buildFocalAnchors(nubiaZ70uCameras(logicalSupportsWide = true))
        val labels = anchors.map { it.label }
        assertTrue("Expected 18mm anchor in $labels", labels.contains("18mm"))
        assertTrue("Expected 35mm anchor in $labels", labels.contains("35mm"))
        assertTrue("Expected 85mm anchor in $labels", labels.contains("85mm"))
    }

    @Test
    fun explicitAnchorTapFromUltraWideSwitchesDirectlyToMainAndTele() {
        // Exact Z70U observed physical lens setup (cam 2 = 0.7025x, cam 0 = 1.0x, cam 3 = 2.0236x)
        val uw = CameraInfo(
            cameraId = "2",
            lensFacing = CameraCharacteristics.LENS_FACING_BACK,
            lensType = LensType.BACK_ULTRA_WIDE,
            physicalCameraIds = emptyList(),
            isoRange = Range(50, 6400),
            exposureTimeRange = Range(100_000L, 1_000_000_000L),
            exposureCompensationRange = Range(-24, 24),
            exposureCompensationStep = 1f / 6f,
            maxZoom = 8f,
            minZoom = 1f,
            sensorOrientation = 90,
            activeArraySize = null,
            focalLength = 1.82f,
            focalLength35mmEquivalent = 24.61f,
            intrinsicZoomRatio = 0.7025332f,
        )
        val main = CameraInfo(
            cameraId = "0",
            lensFacing = CameraCharacteristics.LENS_FACING_BACK,
            lensType = LensType.BACK_MAIN,
            physicalCameraIds = emptyList(),
            isoRange = Range(50, 12800),
            exposureTimeRange = Range(100_000L, 1_000_000_000L),
            exposureCompensationRange = Range(-24, 24),
            exposureCompensationStep = 1f / 6f,
            maxZoom = 8f,
            minZoom = 1f,
            sensorOrientation = 90,
            activeArraySize = null,
            focalLength = 8.29f,
            focalLength35mmEquivalent = 35.03f,
            intrinsicZoomRatio = 1.0f,
        )
        val tele = CameraInfo(
            cameraId = "3",
            lensFacing = CameraCharacteristics.LENS_FACING_BACK,
            lensType = LensType.BACK_TELEPHOTO,
            physicalCameraIds = emptyList(),
            isoRange = Range(50, 6400),
            exposureTimeRange = Range(100_000L, 1_000_000_000L),
            exposureCompensationRange = Range(-24, 24),
            exposureCompensationStep = 1f / 6f,
            maxZoom = 8f,
            minZoom = 1f,
            sensorOrientation = 90,
            activeArraySize = null,
            focalLength = 13.3f,
            focalLength35mmEquivalent = 70.88f,
            intrinsicZoomRatio = 2.0235865f,
        )
        val cameras = listOf(uw, main, tele)

        // Pinching right at 1.0x boundary still keeps hysteresis (no flicker)
        val pinchAtBoundary = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = 1.0f,
            cameras = cameras,
            currentCamera = uw,
            preferSingleLogicalSession = true,
            bypassHysteresis = false,
        )!!
        assertEquals("2", pinchAtBoundary.targetCamera.cameraId)
        assertFalse(pinchAtBoundary.requiresCameraSwitch)

        // Explicit tap on 35mm anchor or macro exit (bypassHysteresis=true) MUST switch to main cam 0
        val tapMain = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = 1.0f,
            cameras = cameras,
            currentCamera = uw,
            preferSingleLogicalSession = true,
            bypassHysteresis = true,
        )!!
        assertEquals("0", tapMain.targetCamera.cameraId)
        assertTrue(tapMain.requiresCameraSwitch)
        assertEquals(1.0f, tapMain.localZoomRatio, 0.01f)

        // Explicit tap on 71mm anchor (bypassHysteresis=true) MUST switch to tele cam 3
        val tapTele = UnifiedZoomCoordinator.resolveTarget(
            requestedUnifiedZoom = 2.0235865f,
            cameras = cameras,
            currentCamera = uw,
            preferSingleLogicalSession = true,
            bypassHysteresis = true,
        )!!
        assertEquals("3", tapTele.targetCamera.cameraId)
        assertTrue(tapTele.requiresCameraSwitch)
        assertEquals(1.0f, tapTele.localZoomRatio, 0.01f)
    }
}
