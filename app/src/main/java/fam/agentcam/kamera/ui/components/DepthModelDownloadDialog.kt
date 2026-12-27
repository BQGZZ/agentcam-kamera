package fam.agentcam.kamera.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fam.agentcam.kamera.R
import fam.agentcam.kamera.ml.DepthModel
import fam.agentcam.kamera.ml.DepthModelDownloadState
import fam.agentcam.kamera.ml.HfModelSource
import kotlin.math.roundToInt

@Composable
fun DepthModelDownloadDialog(
    state: DepthModelDownloadState,
    source: HfModelSource,
    onSourceChange: (HfModelSource) -> Unit,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
    model: DepthModel = DepthModel.DEPTH_ANYTHING_V3,
) {
    val isBusy = state is DepthModelDownloadState.Downloading
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = depthModelDisplayName(model),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column {
                Text(
                    text = when (state) {
                        DepthModelDownloadState.Failed ->
                            stringResource(R.string.depth_model_download_failed)
                        DepthModelDownloadState.Ready ->
                            stringResource(R.string.depth_model_download_ready)
                        else -> stringResource(R.string.depth_model_download_description)
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                if (state == DepthModelDownloadState.Missing || state == DepthModelDownloadState.Failed) {
                    Spacer(modifier = Modifier.height(16.dp))
                    HfModelSourcePicker(source = source, onSourceChange = onSourceChange)
                }
                if (isBusy) {
                    Spacer(modifier = Modifier.height(16.dp))
                    val progress = (state as? DepthModelDownloadState.Downloading)?.progress
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (
                            state is DepthModelDownloadState.Downloading &&
                            state.isInstalling
                        ) {
                            stringResource(R.string.depth_model_installing)
                        } else if (progress != null) {
                            stringResource(
                                R.string.depth_model_downloading_progress,
                                (progress * 100f).roundToInt()
                            )
                        } else {
                            stringResource(R.string.depth_model_downloading)
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            when (state) {
                DepthModelDownloadState.Missing -> {
                    TextButton(onClick = onDownload) {
                        Text(stringResource(R.string.depth_model_download_action))
                    }
                }
                DepthModelDownloadState.Failed -> {
                    TextButton(onClick = onDownload) {
                        Text(stringResource(R.string.depth_model_retry))
                    }
                }
                DepthModelDownloadState.Ready -> {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.depth_model_done))
                    }
                }
                is DepthModelDownloadState.Downloading -> Unit
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    stringResource(
                        if (isBusy) R.string.close else R.string.cancel
                    )
                )
            }
        }
    )
}

@Composable
internal fun depthModelDisplayName(model: DepthModel): String = when (model) {
    DepthModel.DEPTH_ANYTHING_V3 -> stringResource(R.string.depth_model_da3_name)
    DepthModel.PORTRAIT_MATTE -> stringResource(R.string.capture_mode_portrait)
    is DepthModel.Imported -> model.displayName
}
