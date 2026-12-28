package fam.agentcam.kamera.camera

import java.util.Locale

/**
 * Pre-merge overwrite guard for multi-frame capture staging (ROADMAP ALG-02, 0.2.3-alpha).
 *
 * Until the 0.3.0 Bayer multi-frame alignment/merge engine replaces single-frame staging,
 * this guard ensures that if multiple frames of the same format arrive inside a single
 * [CapturedPhoto], frame 0 owns the canonical `$stem.<ext>` path and subsequent frames are
 * staged to distinct indexed files (`${stem}_f01.<ext>`, `${stem}_f02.<ext>`, ...) instead
 * of silently overwriting the primary frame on disk.
 */
class MultiFrameStagingGuard(private val stem: String) {

    data class StagingSlot(
        val fileName: String,
        val frameIndexForFormat: Int,
        val isPrimary: Boolean,
    )

    private var jpgCount = 0
    private var dngCount = 0

    fun nextJpgSlot(): StagingSlot = allocateSlot(ext = "jpg", index = jpgCount++)

    fun nextDngSlot(): StagingSlot = allocateSlot(ext = "dng", index = dngCount++)

    fun extraBurstFrameCount(): Int =
        (jpgCount - 1).coerceAtLeast(0) + (dngCount - 1).coerceAtLeast(0)

    private fun allocateSlot(ext: String, index: Int): StagingSlot {
        val isPrimary = index == 0
        val fileName = if (isPrimary) {
            "$stem.$ext"
        } else {
            String.format(Locale.US, "%s_f%02d.%s", stem, index, ext)
        }
        return StagingSlot(
            fileName = fileName,
            frameIndexForFormat = index,
            isPrimary = isPrimary,
        )
    }
}
