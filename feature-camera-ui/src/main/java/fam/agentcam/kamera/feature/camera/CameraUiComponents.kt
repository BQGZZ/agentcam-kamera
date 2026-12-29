package fam.agentcam.kamera.feature.camera

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fam.agentcam.kamera.core.agent.AgentTunePhase
import fam.agentcam.kamera.core.agent.AgentTuneUiState
import fam.agentcam.kamera.core.agent.DetectedFaceBox
import fam.agentcam.kamera.core.capture.HardwareCameraReadout
import fam.agentcam.kamera.core.capture.KameraFlashMode
import fam.agentcam.kamera.core.capture.KameraTimerMode
import fam.agentcam.kamera.core.settings.HardwareProfile
import fam.agentcam.kamera.core.settings.KameraMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun DualModePill(
    currentMode: KameraMode,
    onSelectMode: (KameraMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.58f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        KameraMode.entries.forEach { mode ->
            val selected = currentMode == mode
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 13.dp, vertical = 5.dp),
            ) {
                Text(
                    text = mode.labelZh,
                    color = if (selected) Color.Black else Color.White.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

/**
 * Shared top hardware profile rail (Snap & Pro):
 * Built-in hardware profiles (默认 / 街头35mm / 暗夜低噪 / 人像浅景深) + user-writable C1 / C2.
 * Strictly binds focal length & exposure bounds ONLY — never modifies color LUT/recipes.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HardwareProfileBar(
    profiles: List<HardwareProfile>,
    activeProfileId: String,
    onSelectProfile: (HardwareProfile) -> Unit,
    onSaveUserSlot: (HardwareProfile) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 2.dp, end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        items(profiles, key = { it.id }) { profile ->
            val selected = profile.id == activeProfileId
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = when {
                    selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.92f)
                    profile.isUserSlot && !profile.isPopulated -> Color.Black.copy(alpha = 0.35f)
                    else -> Color.Black.copy(alpha = 0.52f)
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .border(
                        width = if (profile.isUserSlot) 1.dp else 0.dp,
                        color = if (profile.isUserSlot) Color.White.copy(alpha = 0.35f) else Color.Transparent,
                        shape = RoundedCornerShape(14.dp),
                    )
                    .combinedClickable(
                        onClick = { onSelectProfile(profile) },
                        onLongClick = {
                            if (profile.isUserSlot) onSaveUserSlot(profile)
                        },
                    ),
            ) {
                Text(
                    text = if (profile.isUserSlot && !profile.isPopulated) "${profile.labelZh}+" else profile.labelZh,
                    color = if (selected) Color.Black else Color.White.copy(alpha = 0.92f),
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/**
 * Top "快捷" quick drawer with strictly 5 live hardware/capture actions:
 * Flash (关/闪/常亮), Self-Timer (关/3s/10s), 暗屏静音 (auto-disables flash), 连拍锁色 (AWB lock), 保留氛围光.
 */
@Composable
fun QuickDrawerPanel(
    visible: Boolean,
    flashMode: KameraFlashMode,
    hasFlashUnit: Boolean,
    timerMode: KameraTimerMode,
    nightStealthMode: Boolean,
    sessionColorLock: Boolean,
    preserveWeirdLight: Boolean,
    onCycleFlash: () -> Unit,
    onCycleTimer: () -> Unit,
    onToggleNightStealth: () -> Unit,
    onToggleSessionColorLock: () -> Unit,
    onTogglePreserveWeirdLight: () -> Unit,
) {
    AnimatedVisibility(visible = visible) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black.copy(alpha = 0.72f))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                QuickChip(
                    label = if (!hasFlashUnit) "无闪光灯" else "闪光:${flashMode.labelZh}",
                    active = hasFlashUnit && flashMode != KameraFlashMode.OFF && !nightStealthMode,
                    enabled = hasFlashUnit && !nightStealthMode,
                    onClick = onCycleFlash,
                )
                QuickChip(
                    label = "定时:${timerMode.labelZh}",
                    active = timerMode != KameraTimerMode.OFF,
                    onClick = onCycleTimer,
                )
                QuickChip(
                    label = "暗屏静音",
                    active = nightStealthMode,
                    onClick = onToggleNightStealth,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                QuickChip(
                    label = if (sessionColorLock) "连拍锁色·开" else "连拍锁色",
                    active = sessionColorLock,
                    onClick = onToggleSessionColorLock,
                )
                QuickChip(
                    label = if (preserveWeirdLight) "保留氛围光·开" else "保留氛围光",
                    active = preserveWeirdLight,
                    onClick = onTogglePreserveWeirdLight,
                )
            }
        }
    }
}

@Composable
private fun QuickChip(
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = when {
            !enabled -> Color(0xFF1A1A1A)
            active -> MaterialTheme.colorScheme.primary
            else -> Color(0xFF282828)
        },
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> Color.White.copy(alpha = 0.35f)
                active -> Color.Black
                else -> Color.White
            },
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
        )
    }
}

@Composable
fun SingleRowParameterBar(
    readout: HardwareCameraReadout,
    equivalentFocalMm: Int?,
    unifiedZoomRatio: Float,
    saveDng: Boolean,
    pendingSaveCount: Int,
    thermalThrottled: Boolean,
    weirdLightHint: String? = null,
) {
    val focalText = equivalentFocalMm?.let { "${it}mm" }
        ?: String.format(Locale.US, "%.1fx", unifiedZoomRatio)
    val apertureText = if (readout.currentAperture > 0f) {
        "f/${formatApertureCompact(readout.currentAperture)}"
    } else null
    val shutterText = formatShutterCompact(readout.shutterSpeedNs)
    val evText = String.format(Locale.US, "%+.1fEV", readout.exposureCompensation * readout.exposureCompStep)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.46f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(focalText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        if (apertureText != null) {
            Text(apertureText, color = Color(0xFFFFD54F), fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
        Text(shutterText, color = Color.White.copy(alpha = 0.92f), fontSize = 11.sp)
        Text("ISO${readout.iso}", color = Color.White.copy(alpha = 0.92f), fontSize = 11.sp)
        Text(evText, color = Color.White.copy(alpha = 0.92f), fontSize = 11.sp)
        Text(
            text = buildString {
                if (pendingSaveCount > 0) append("落盘($pendingSaveCount)")
                else append(if (saveDng) "DNG+JPG" else "JPG")
                if (thermalThrottled) append("·温控")
                else if (weirdLightHint != null) append("·氛围")
            },
            color = if (thermalThrottled) Color(0xFFFFC107) else MaterialTheme.colorScheme.primary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Real-time 64-bin luminance histogram shown in Pro mode. */
@Composable
fun LiveHistogramOverlay(
    bins: FloatArray,
    modifier: Modifier = Modifier,
) {
    if (bins.isEmpty()) return
    Canvas(
        modifier = modifier
            .width(96.dp)
            .height(34.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.50f))
            .border(0.5.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(6.dp))
            .padding(horizontal = 3.dp, vertical = 3.dp),
    ) {
        val count = bins.size
        val stepX = size.width / (count - 1).coerceAtLeast(1)
        val path = Path().apply {
            moveTo(0f, size.height)
            for (i in 0 until count) {
                val x = i * stepX
                val y = size.height * (1f - bins[i].coerceIn(0f, 1f))
                lineTo(x, y)
            }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(path = path, color = Color.White.copy(alpha = 0.35f))
        drawPath(path = path, color = Color.White.copy(alpha = 0.85f), style = Stroke(width = 1.2f))
    }
}

/** Calm BlazeFace subject indicator drawing subtle corner brackets + eye-ready dot. */
@Composable
fun FaceDetectionOverlay(
    faces: List<DetectedFaceBox>,
    isFrontCamera: Boolean,
    modifier: Modifier = Modifier,
) {
    if (faces.isEmpty()) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val primary = faces.firstOrNull() ?: return@Canvas
        val leftX = primary.left * size.width
        val rightX = primary.right * size.width
        val topY = primary.top * size.height
        val bottomY = primary.bottom * size.height
        val bw = (rightX - leftX).coerceAtLeast(24f)
        val bh = (bottomY - topY).coerceAtLeast(24f)
        val corner = minOf(bw, bh) * 0.22f
        val strokeColor = Color(0xFFFFD54F).copy(alpha = 0.82f)
        val stroke = 2.5f

        // 4 subtle corners
        drawLine(strokeColor, Offset(leftX, topY), Offset(leftX + corner, topY), stroke)
        drawLine(strokeColor, Offset(leftX, topY), Offset(leftX, topY + corner), stroke)
        drawLine(strokeColor, Offset(rightX, topY), Offset(rightX - corner, topY), stroke)
        drawLine(strokeColor, Offset(rightX, topY), Offset(rightX, topY + corner), stroke)
        drawLine(strokeColor, Offset(leftX, bottomY), Offset(leftX + corner, bottomY), stroke)
        drawLine(strokeColor, Offset(leftX, bottomY), Offset(leftX, bottomY - corner), stroke)
        drawLine(strokeColor, Offset(rightX, bottomY), Offset(rightX - corner, bottomY), stroke)
        drawLine(strokeColor, Offset(rightX, bottomY), Offset(rightX, bottomY - corner), stroke)

        val (ex, ey) = primary.eyeFocusPoint()
        val mappedEx = ex * size.width
        drawCircle(
            color = strokeColor,
            radius = 3.5f,
            center = Offset(mappedEx, ey * size.height),
        )
    }
}

/**
 * Lower-screen One-Shot Agent Trigger + Dual-State Reversible Anchor ("还原原始" ↔ "还原智能处理" / "恢复智能处理").
 * Auto-collapses after 6s of inactivity into a minimal corner badge; tap expands back.
 */
@Composable
fun AgentTuneBar(
    agentState: AgentTuneUiState,
    isTuningBusy: Boolean,
    depthReady: Boolean,
    onTriggerOneShotTune: () -> Unit,
    onTapRevert: () -> Unit,
    onExpandCornerBadge: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Dedicated manual One-Shot Full-Capability Agent button: neutral gray when inactive, bright when active
        val isActive = isTuningBusy ||
            agentState.phase == AgentTunePhase.TUNED_CLEAN ||
            agentState.phase == AgentTunePhase.USER_MODIFIED
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = when {
                isTuningBusy -> MaterialTheme.colorScheme.primary.copy(alpha = 0.78f)
                isActive -> MaterialTheme.colorScheme.primary
                else -> Color(0xFF424242)
            },
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .border(
                    width = 1.dp,
                    color = if (isActive) MaterialTheme.colorScheme.primary else Color(0xFF6E6E6E),
                    shape = RoundedCornerShape(16.dp),
                )
                .clickable(enabled = !isTuningBusy, onClick = onTriggerOneShotTune),
        ) {
            Text(
                text = when {
                    isTuningBusy -> "智能分析中…"
                    depthReady -> "✦ 智能托管"
                    else -> "✦ 智能托管(L1/人脸)"
                },
                color = if (isActive) Color.Black else Color(0xFFD6D6D6),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        // Dual-state temporary revert pill OR collapsed corner badge (after 6s inactivity)
        if (agentState.isVisible) {
            if (agentState.isCollapsedToBadge) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.68f),
                    modifier = Modifier
                        .clip(CircleShape)
                        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f), CircleShape)
                        .clickable(onClick = onExpandCornerBadge),
                ) {
                    Text(
                        text = "↺",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    agentState.summaryCue?.let { cue ->
                        Text(
                            text = cue,
                            color = Color.White.copy(alpha = 0.86f),
                            fontSize = 10.sp,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.Black.copy(alpha = 0.56f))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (agentState.phase == AgentTunePhase.USER_MODIFIED) {
                            Color(0xFF2E7D32)
                        } else {
                            Color(0xFF2B2B2B)
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                            .clickable(onClick = onTapRevert),
                    ) {
                        Text(
                            text = "↺ ${agentState.revertButtonLabelZh}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

fun formatShutterCompact(ns: Long): String {
    if (ns <= 0L) return "AUTO"
    val seconds = ns / 1_000_000_000.0
    return if (seconds >= 0.5) {
        String.format(Locale.US, "%.1fs", seconds)
    } else {
        "1/${(1.0 / seconds).roundToInt().coerceAtLeast(1)}s"
    }
}

fun formatApertureCompact(f: Float): String =
    if (abs(f - f.toInt()) < 0.05f) "${f.toInt()}.0"
    else String.format(Locale.US, "%.2f", f).trimEnd('0').trimEnd('.')
