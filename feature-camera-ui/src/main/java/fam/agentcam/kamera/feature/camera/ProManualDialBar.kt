package fam.agentcam.kamera.feature.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fam.agentcam.kamera.core.capture.HardwareCameraReadout
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ProDialParameter(val labelZh: String) {
    EV("EV"),
    ISO("ISO"),
    SHUTTER("快门"),
    WB("色温"),
    APERTURE("光圈"),
    FOCUS("对焦"),
}

/**
 * Full 6-parameter hardware manual control deck for Pro ("专业") mode:
 * EV / ISO / Shutter / WB Kelvin / Z70U 35mm Variable Aperture (f/1.59-f/4.0) / Manual Focus + Peaking.
 */
@Composable
fun ProManualDialBar(
    readout: HardwareCameraReadout,
    focusPeakingEnabled: Boolean,
    onSetEv: (Int) -> Unit,
    onSetIsoAuto: () -> Unit,
    onSetIso: (Int) -> Unit,
    onSetShutterAuto: () -> Unit,
    onSetShutterNs: (Long) -> Unit,
    onSetWbAuto: () -> Unit,
    onSetWbKelvin: (Int) -> Unit,
    onSetApertureAuto: () -> Unit,
    onSetAperture: (Float) -> Unit,
    onSetAutoFocus: () -> Unit,
    onSetFocusDistance: (Float) -> Unit,
    onToggleFocusPeaking: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedParam by remember { mutableStateOf<ProDialParameter?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = 0.64f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        // Expanded slider / stop strip for selected parameter
        selectedParam?.let { param ->
            when (param) {
                ProDialParameter.EV -> {
                    val minEv = readout.exposureCompMin.coerceAtLeast(-12)
                    val maxEv = readout.exposureCompMax.coerceAtLeast(minEv + 1).coerceAtMost(12)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DialResetChip("0 EV", readout.exposureCompensation == 0) { onSetEv(0) }
                        Slider(
                            value = readout.exposureCompensation.toFloat().coerceIn(minEv.toFloat(), maxEv.toFloat()),
                            onValueChange = { onSetEv(it.roundToInt()) },
                            valueRange = minEv.toFloat()..maxEv.toFloat(),
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                    }
                }
                ProDialParameter.ISO -> {
                    val stops = listOf(50, 100, 200, 400, 800, 1600, 3200, 6400)
                        .filter { it in readout.isoMin..readout.isoMax }
                        .ifEmpty { listOf(100, 200, 400, 800, 1600) }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        item { DialResetChip("AUTO", readout.isIsoAuto, onSetIsoAuto) }
                        items(stops) { stop ->
                            DialResetChip("$stop", !readout.isIsoAuto && readout.iso == stop) { onSetIso(stop) }
                        }
                    }
                }
                ProDialParameter.SHUTTER -> {
                    val stopsNs = listOf(
                        250_000L,       // 1/4000
                        500_000L,       // 1/2000
                        1_000_000L,     // 1/1000
                        2_000_000L,     // 1/500
                        4_000_000L,     // 1/250
                        8_000_000L,     // 1/125
                        16_666_666L,    // 1/60
                        33_333_333L,    // 1/30
                        66_666_666L,    // 1/15
                        125_000_000L,   // 1/8
                        250_000_000L,   // 1/4
                        500_000_000L,   // 0.5s
                        1_000_000_000L, // 1.0s
                    ).filter { it in readout.shutterMinNs..readout.shutterMaxNs }
                        .ifEmpty { listOf(4_000_000L, 8_000_000L, 16_666_666L, 33_333_333L, 66_666_666L) }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        item { DialResetChip("AUTO", readout.isShutterAuto, onSetShutterAuto) }
                        items(stopsNs) { ns ->
                            val isMatch = !readout.isShutterAuto && abs(readout.shutterSpeedNs - ns) < (ns * 0.15)
                            DialResetChip(formatShutterCompact(ns), isMatch) { onSetShutterNs(ns) }
                        }
                    }
                }
                ProDialParameter.WB -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DialResetChip("AWB", readout.isAwbAuto, onSetWbAuto)
                        Slider(
                            value = readout.awbKelvin.toFloat().coerceIn(2500f, 8000f),
                            onValueChange = { onSetWbKelvin((it / 100f).roundToInt() * 100) },
                            valueRange = 2500f..8000f,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        Text("${readout.awbKelvin}K", color = Color.White, fontSize = 11.sp)
                    }
                }
                ProDialParameter.APERTURE -> {
                    val stops = readout.availableApertures
                    if (stops.size <= 1) {
                        Text(
                            text = "当前焦段为固定光圈 ${if (readout.currentAperture > 0f) "f/${formatApertureCompact(readout.currentAperture)}" else ""}",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    } else {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                        ) {
                            item { DialResetChip("AUTO", readout.isApertureAuto, onSetApertureAuto) }
                            items(stops) { f ->
                                val isMatch = !readout.isApertureAuto && abs(readout.currentAperture - f) < 0.06f
                                DialResetChip("f/${formatApertureCompact(f)}", isMatch) { onSetAperture(f) }
                            }
                        }
                    }
                }
                ProDialParameter.FOCUS -> {
                    val maxDiopter = readout.minFocusDistance.coerceAtLeast(1f)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DialResetChip("AF", readout.isAutoFocus, onSetAutoFocus)
                        DialResetChip("峰值", focusPeakingEnabled, onToggleFocusPeaking)
                        Slider(
                            value = readout.focusDistance.coerceIn(0f, maxDiopter),
                            onValueChange = { onSetFocusDistance(it) },
                            valueRange = 0f..maxDiopter,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        // 6 compact hardware parameter buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ProDialButton(
                title = "EV",
                value = String.format(Locale.US, "%+.1f", readout.exposureCompensation * readout.exposureCompStep),
                isManual = readout.exposureCompensation != 0,
                selected = selectedParam == ProDialParameter.EV,
                onClick = { selectedParam = if (selectedParam == ProDialParameter.EV) null else ProDialParameter.EV },
            )
            ProDialButton(
                title = "ISO",
                value = if (readout.isIsoAuto) "A" else "${readout.iso}",
                isManual = !readout.isIsoAuto,
                selected = selectedParam == ProDialParameter.ISO,
                onClick = { selectedParam = if (selectedParam == ProDialParameter.ISO) null else ProDialParameter.ISO },
            )
            ProDialButton(
                title = "快门",
                value = if (readout.isShutterAuto) "A" else formatShutterCompact(readout.shutterSpeedNs),
                isManual = !readout.isShutterAuto,
                selected = selectedParam == ProDialParameter.SHUTTER,
                onClick = { selectedParam = if (selectedParam == ProDialParameter.SHUTTER) null else ProDialParameter.SHUTTER },
            )
            ProDialButton(
                title = "色温",
                value = if (readout.isAwbAuto) "AWB" else "${readout.awbKelvin}K",
                isManual = !readout.isAwbAuto,
                selected = selectedParam == ProDialParameter.WB,
                onClick = { selectedParam = if (selectedParam == ProDialParameter.WB) null else ProDialParameter.WB },
            )
            ProDialButton(
                title = "光圈",
                value = when {
                    readout.currentAperture > 0f -> "f/${formatApertureCompact(readout.currentAperture)}"
                    else -> "固定"
                },
                isManual = !readout.isApertureAuto && readout.availableApertures.size > 1,
                selected = selectedParam == ProDialParameter.APERTURE,
                onClick = { selectedParam = if (selectedParam == ProDialParameter.APERTURE) null else ProDialParameter.APERTURE },
            )
            ProDialButton(
                title = "对焦",
                value = if (readout.isAutoFocus) "AF" else "MF",
                isManual = !readout.isAutoFocus || focusPeakingEnabled,
                selected = selectedParam == ProDialParameter.FOCUS,
                onClick = { selectedParam = if (selectedParam == ProDialParameter.FOCUS) null else ProDialParameter.FOCUS },
            )
        }
    }
}

@Composable
private fun ProDialButton(
    title: String,
    value: String,
    isManual: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                    else -> Color.Transparent
                }
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 9.sp,
        )
        Text(
            text = value,
            color = if (isManual || selected) MaterialTheme.colorScheme.primary else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun DialResetChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (active) MaterialTheme.colorScheme.primary else Color(0xFF282828),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (active) Color.Black else Color.White,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
