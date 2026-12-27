package fam.agentcam.kamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import fam.agentcam.kamera.ui.camera.CameraScreen
import fam.agentcam.kamera.ui.settings.SettingsScreen
import fam.agentcam.kamera.ui.studio.StudioGalleryScreen
import fam.agentcam.kamera.ui.theme.KameraTheme
import fam.agentcam.kamera.viewmodel.KameraViewModel

object Routes {
    const val CAMERA = "camera"
    const val SETTINGS = "settings"
    const val STUDIO = "studio"
}

/**
 * Clean-room MainActivity for AgentKamera (fam.agentcam.kamera).
 *
 * - Single mandatory runtime permission: CAMERA (zero storage/audio/overlay popups).
 * - Handles Nubia Z70U physical two-stage shutter (KEYCODE_FOCUS / KEYCODE_CAMERA) and volume keys.
 * - Accepts zero-permission ACTION_SEND image intakes directly into Studio.
 */
open class MainActivity : ComponentActivity() {

    open val isSecureCamera: Boolean = false

    private val viewModel: KameraViewModel by viewModels()
    private var hasCameraPermission by mutableStateOf(false)
    private var startRoute by mutableStateOf(Routes.CAMERA)

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    open fun openUnlocked(route: String) {
        startRoute = route
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        hasCameraPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCameraPermission) {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        handleIncomingIntent(intent)

        setContent {
            KameraTheme {
                if (!hasCameraPermission) {
                    CameraPermissionGate(
                        onRequestPermission = {
                            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    )
                } else {
                    val navController = rememberNavController()
                    NavHost(
                        navController = navController,
                        startDestination = startRoute,
                    ) {
                        composable(Routes.CAMERA) {
                            CameraScreen(
                                viewModel = viewModel,
                                isSecureCamera = isSecureCamera,
                                onOpenSettings = {
                                    if (isSecureCamera) openUnlocked(Routes.SETTINGS)
                                    else navController.navigate(Routes.SETTINGS)
                                },
                                onOpenStudio = {
                                    if (isSecureCamera) openUnlocked(Routes.STUDIO)
                                    else navController.navigate(Routes.STUDIO)
                                },
                            )
                        }
                        composable(Routes.SETTINGS) {
                            SettingsScreen(
                                viewModel = viewModel,
                                onBack = { navController.popBackStack() },
                            )
                        }
                        composable(Routes.STUDIO) {
                            StudioGalleryScreen(
                                viewModel = viewModel,
                                onBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val requestedRoute = intent.getStringExtra("route")
        if (!requestedRoute.isNullOrBlank()) {
            startRoute = requestedRoute
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) {
                    viewModel.addSharedIntakeUris(listOf(uri))
                    startRoute = Routes.STUDIO
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) {
                    viewModel.addSharedIntakeUris(uris)
                    startRoute = Routes.STUDIO
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data
                if (uri != null && uri.toString().endsWith(".json", ignoreCase = true)) {
                    runCatching {
                        contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()?.let { json ->
                        viewModel.importRecipeJson(json)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasCameraPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCameraPermission) {
            viewModel.onActivityResume()
        }
    }

    override fun onPause() {
        viewModel.onActivityPause()
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!viewModel.settings.value.hardwareShutterAndVolumeKeys) {
            return super.onKeyDown(keyCode, event)
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_FOCUS -> {
                if (event?.repeatCount == 0) viewModel.onPhysicalHalfPress(true)
                true
            }
            KeyEvent.KEYCODE_CAMERA,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (event?.repeatCount == 0) viewModel.capturePhoto()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_FOCUS && viewModel.settings.value.hardwareShutterAndVolumeKeys) {
            viewModel.onPhysicalHalfPress(false)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

@Composable
private fun CameraPermissionGate(onRequestPermission: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "需要相机权限",
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Kamera 仅申请 1 项必选相机权限；照片通过 Scoped Storage 保存，无需相册与存储权限，纯离线 0 外联。",
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.75f),
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(onClick = onRequestPermission) {
            Text("授予相机权限")
        }
    }
}
