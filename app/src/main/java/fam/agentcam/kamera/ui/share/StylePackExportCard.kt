// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.ui.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fam.agentcam.kamera.core.plugin.StylePackExportCoordinator.StylePackSummary
import fam.agentcam.kamera.core.plugin.StylePackExportCoordinator.UiState
import java.util.Locale

/**
 * Standalone, ViewModel-free style pack export / share confirmation card (Task 2B).
 *
 * Intentionally NOT wired into KameraViewModel or StudioScreen in this PR. Host glue only needs to:
 * - Show StylePackSummary + pre-export warnings (from inspectCustomLutDirectory) in [summary] / [warnings].
 * - Run StylePackExportCoordinator.exportFromCustomLutDirectory on Dispatchers.IO when [onExportClick] fires.
 * - On UiState.Ready, enable [onShareClick] (host launches FileProvider ACTION_SEND for the cached file).
 */
@Composable
fun StylePackExportCard(
    summary: StylePackSummary,
    state: UiState,
    onExportClick: () -> Unit,
    onShareClick: () -> Unit,
    modifier: Modifier = Modifier,
    warnings: List<String> = emptyList(),
    onDismiss: (() -> Unit)? = null,
) {
    val shownSummary = if (state is UiState.Ready) state.summary else summary
    val shownWarnings = when (state) {
        is UiState.Ready -> state.warnings
        else -> warnings
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF1E1E1E), RoundedCornerShape(16.dp))
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "导出风格整包",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            if (onDismiss != null) {
                TextButton(onClick = onDismiss) {
                    Text(text = "关闭", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "预设 ${shownSummary.recipeCount} 套 · 拍摄档位 ${shownSummary.profileCount} 个 · 内嵌自定义滤镜 ${shownSummary.embeddedCustomCubeCount} 个",
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 13.sp,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "只内嵌自定义 .cube 滤镜；内置滤镜保留 ID 不重复打包，对方 App 内可直接使用。",
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 11.sp,
        )

        if (shownWarnings.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            shownWarnings.forEach { w ->
                Text(
                    text = "· $w",
                    color = Color(0xFFFFC107),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }

        when (state) {
            is UiState.Ready -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "已生成：${state.suggestedFileName}（${formatSizeLabel(state.zipByteCount)}）",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                )
            }
            is UiState.Failed -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = state.messageZh,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                )
            }
            else -> Unit
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onExportClick,
                enabled = state != UiState.Exporting,
            ) {
                Text(
                    text = when (state) {
                        is UiState.Exporting -> "导出中…"
                        is UiState.Ready -> "重新导出"
                        else -> "导出整包"
                    },
                )
            }
            if (state is UiState.Ready) {
                OutlinedButton(onClick = onShareClick) {
                    Text(text = "分享 .agentcam.zip")
                }
            }
        }
    }
}

private fun formatSizeLabel(bytes: Int): String {
    val kb = bytes.coerceAtLeast(0) / 1024.0
    return if (kb >= 1024.0) {
        String.format(Locale.US, "%.2f MB", kb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f KB", kb)
    }
}
