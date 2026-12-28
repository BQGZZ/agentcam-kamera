package fam.agentcam.kamera.ui.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fam.agentcam.kamera.camera.MacroCapturePolicy

/**
 * Compact macro focus bar for the traditional direct-control macro session (#59).
 *
 * - Dragging the slider or tapping +/- calls onSetFocusDistance (gateway switches to MF automatically).
 * - AF chip returns to autofocus via onSetAutoFocus.
 * - Peaking chip toggles macro session peaking without mutating user global peaking preference.
 */
@Composable
fun MacroAssistBar(
    isAutoFocus: Boolean,
    focusDiopters: Float,
    maxFocusDiopters: Float,
    peakingEnabled: Boolean,
    onSetAutoFocus: () -> Unit,
    onSetFocusDistance: (Float) -> Unit,
    onTogglePeaking: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val maxDiopter = if (maxFocusDiopters.isFinite()) maxFocusDiopters.coerceAtLeast(1f) else 1f
    val currentDiopter = if (focusDiopters.isFinite()) focusDiopters.coerceIn(0f, maxDiopter) else 0f

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF262626))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MacroChip(
            label = if (isAutoFocus) "AF" else "MF",
            active = isAutoFocus,
            onClick = onSetAutoFocus,
        )
        MacroChip(
            label = "−",
            active = false,
            onClick = {
                onSetFocusDistance(
                    MacroCapturePolicy.stepFocusDistance(
                        currentDiopters = currentDiopter,
                        deltaDiopters = -MacroCapturePolicy.DEFAULT_MF_STEP_DIOPTERS,
                        maxFocusDiopters = maxDiopter,
                    )
                )
            },
        )
        Slider(
            value = currentDiopter,
            onValueChange = { value -> onSetFocusDistance(value) },
            valueRange = 0f..maxDiopter,
            modifier = Modifier.weight(1f),
        )
        MacroChip(
            label = "+",
            active = false,
            onClick = {
                onSetFocusDistance(
                    MacroCapturePolicy.stepFocusDistance(
                        currentDiopters = currentDiopter,
                        deltaDiopters = MacroCapturePolicy.DEFAULT_MF_STEP_DIOPTERS,
                        maxFocusDiopters = maxDiopter,
                    )
                )
            },
        )
        Text(
            text = MacroCapturePolicy.focusDistanceCmText(currentDiopter),
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Normal,
        )
        MacroChip(
            label = "峰值",
            active = peakingEnabled,
            onClick = onTogglePeaking,
        )
    }
}

@Composable
private fun MacroChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) MaterialTheme.colorScheme.primary else Color(0xFF3A3A3A))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = if (active) Color.Black else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
