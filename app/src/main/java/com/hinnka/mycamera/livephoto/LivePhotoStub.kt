package com.hinnka.mycamera.livephoto

import android.content.Context

/** V1 is static-photo only; LivePhotoRecorder is a no-op placeholder. */
class LivePhotoRecorder(@Suppress("UNUSED_PARAMETER") context: Context) {
    class Capture

    fun startRecording() = Unit
    fun stopRecording() = Unit
    fun stopRecordingAndAwaitRelease() = Unit
    fun snapshot(): Capture? = null
    fun snapshotAt(@Suppress("UNUSED_PARAMETER") timestampUs: Long): Capture? = null
    fun cancelCapture(@Suppress("UNUSED_PARAMETER") capture: Capture) = Unit
}
