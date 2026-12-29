package fam.agentcam.kamera.utils

import android.os.Process
import android.os.SystemClock
import fam.agentcam.kamera.BuildConfig
import java.util.concurrent.atomic.AtomicBoolean

object StartupTrace {
    private const val TAG = "StartupTrace"
    val ENABLED: Boolean
        get() = BuildConfig.DEBUG
    private val processStartElapsedMs = Process.getStartElapsedRealtime()
    private val fullyDrawnReported = AtomicBoolean(false)

    fun mark(stage: String, detail: String? = null) {
        if (!ENABLED) return
        val sinceProcessStart = SystemClock.elapsedRealtime() - processStartElapsedMs
        val suffix = detail?.takeIf { it.isNotBlank() }?.let { " | $it" } ?: ""
        FlightRecorder.recordStartupSpan(stage, sinceProcessStart, durationMs = null, detail = detail)
        PLog.i(TAG, "$stage @ ${sinceProcessStart}ms$suffix")
    }

    inline fun <T> measure(stage: String, detail: String? = null, block: () -> T): T {
        if (!ENABLED) return block()
        val start = SystemClock.elapsedRealtime()
        return try {
            block()
        } finally {
            recordMeasureFinished(stage, detail, start)
        }
    }

    @PublishedApi
    internal fun recordMeasureFinished(stage: String, detail: String?, startElapsedMs: Long) {
        val end = SystemClock.elapsedRealtime()
        val duration = end - startElapsedMs
        val sinceProcessStart = end - processStartElapsedMs
        val suffix = detail?.takeIf { it.isNotBlank() }?.let { " | $it" } ?: ""
        FlightRecorder.recordStartupSpan(stage, sinceProcessStart, durationMs = duration, detail = detail)
        PLog.i(TAG, "$stage finished in ${duration}ms @ ${sinceProcessStart}ms$suffix")
    }

    fun reportFullyDrawn(stage: String) {
        if (!ENABLED) return
        if (fullyDrawnReported.compareAndSet(false, true)) {
            mark(stage)
        }
    }
}
