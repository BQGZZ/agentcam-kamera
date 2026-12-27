package fam.agentcam.kamera.ui.studio

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import fam.agentcam.kamera.feature.studio.StudioScreen
import fam.agentcam.kamera.viewmodel.KameraViewModel

/**
 * Thin :app host bridging [KameraViewModel] to the decoupled `:feature-studio` [StudioScreen].
 */
@Composable
fun StudioGalleryScreen(
    viewModel: KameraViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    StudioScreen(
        sessions = uiState.studioSessions,
        stackedCaptures = uiState.stackedCaptures,
        sharedIntakeUris = uiState.sharedIntakeUris,
        allLooks = uiState.allLooks,
        statusMessage = uiState.lastStatusBanner,
        onBack = onBack,
        onRefresh = viewModel::refreshStudioCaptures,
        onLoadSessionCaptures = viewModel::loadSessionCaptures,
        onPreviewRedevelop = viewModel::previewStudioRedevelop,
        onExportRedeveloped = viewModel::exportStudioRedeveloped,
        onExportBrightSocialCopy = viewModel::exportStudioBrightSocialCopy,
        onShareUri = { uri ->
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(shareIntent, "分享照片"))
        },
    )
}
