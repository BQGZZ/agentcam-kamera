package com.hinnka.mycamera.ui.studio

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.hinnka.mycamera.gallery.StackedCaptureItem
import com.hinnka.mycamera.viewmodel.KameraViewModel
import kotlinx.coroutines.launch

/**
 * Clean zero-permission Scoped Storage Studio Gallery.
 *
 * - Displays app-owned MediaStore captures with JPG+DNG folded into a single card (Axiom #2).
 * - Accepts images shared via zero-permission ACTION_SEND from the phone's native camera.
 * - Supports non-destructive Adobe DNG SDK + Khronos PBR Neutral preview development.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioGalleryScreen(
    viewModel: KameraViewModel,
    onBack: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()

    var selectedItem by remember { mutableStateOf<StackedCaptureItem?>(null) }
    var selectedSharedUri by remember { mutableStateOf<Uri?>(null) }
    var developedDngBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isDeveloping by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refreshStudioCaptures()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            selectedItem != null -> selectedItem!!.stem
                            selectedSharedUri != null -> "外部分享入库图片"
                            else -> "后置工作室（零相册权限）"
                        }
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (selectedItem != null || selectedSharedUri != null) {
                                selectedItem = null
                                selectedSharedUri = null
                                developedDngBitmap?.recycle()
                                developedDngBitmap = null
                            } else {
                                onBack()
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color.Black),
        ) {
            when {
                selectedItem != null -> {
                    val item = selectedItem!!
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            when {
                                isDeveloping -> CircularProgressIndicator()
                                developedDngBitmap != null -> Image(
                                    bitmap = developedDngBitmap!!.asImageBitmap(),
                                    contentDescription = item.stem,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                item.previewUri != null -> AsyncImage(
                                    model = item.previewUri,
                                    contentDescription = item.stem,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (item.dngUri != null) {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            isDeveloping = true
                                            developedDngBitmap?.recycle()
                                            developedDngBitmap = viewModel.developDngUriToBitmap(item.dngUri)
                                            isDeveloping = false
                                        }
                                    },
                                    enabled = !isDeveloping,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("DNG SDK 原画软解（PBR Neutral）")
                                }
                            }
                        }
                    }
                }

                selectedSharedUri != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model = selectedSharedUri,
                            contentDescription = "Shared photo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                uiState.stackedCaptures.isEmpty() && uiState.sharedIntakeUris.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("暂无拍摄记录", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "本应用拍摄的 JPG+DNG 会自动叠合显示在此处；也可从系统相册通过「分享 → Kamera」零权限送入工作室。",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp,
                        )
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(uiState.sharedIntakeUris, key = { "shared_$it" }) { uri ->
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF1A1A1A))
                                    .clickable { selectedSharedUri = uri },
                            ) {
                                AsyncImage(
                                    model = uri,
                                    contentDescription = "Shared image",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Surface(
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = RoundedCornerShape(4.dp),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(4.dp),
                                ) {
                                    Text(
                                        text = "外部导入",
                                        color = Color.Black,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }

                        items(uiState.stackedCaptures, key = { it.stem }) { item ->
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF1A1A1A))
                                    .clickable { selectedItem = item },
                            ) {
                                AsyncImage(
                                    model = item.previewUri,
                                    contentDescription = item.stem,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (item.hasDng) {
                                    Surface(
                                        color = Color.Black.copy(alpha = 0.72f),
                                        shape = RoundedCornerShape(4.dp),
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp),
                                    ) {
                                        Text(
                                            text = if (item.jpgUri != null) "RAW+JPG" else "DNG",
                                            color = MaterialTheme.colorScheme.primary,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
