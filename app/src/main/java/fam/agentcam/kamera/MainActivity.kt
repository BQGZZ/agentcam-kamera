package fam.agentcam.kamera

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import fam.agentcam.kamera.ui.camera.CameraScreen
import fam.agentcam.kamera.ui.settings.SettingsScreen
import fam.agentcam.kamera.ui.studio.StudioGalleryScreen
import fam.agentcam.kamera.ui.theme.KameraTheme
import fam.agentcam.kamera.utils.AppLocaleLock
import fam.agentcam.kamera.viewmodel.KameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

object Routes {
    const val CAMERA = "camera"
    const val SETTINGS = "settings"
    const val STUDIO = "studio"
}

/** Whitelist validation preventing exported Intent route injection crashes. */
internal fun sanitizeExternalRoute(raw: String?): String? = when (raw) {
    Routes.CAMERA, Routes.SETTINGS, Routes.STUDIO -> raw
    else -> null
}

/**
 * Clean-room MainActivity for AgentKamera (fam.agentcam.kamera).
 *
 * - Single mandatory runtime permission: CAMERA (zero storage/audio/overlay popups).
 * - Handles Nubia Z70U physical two-stage shutter (KEYCODE_FOCUS / KEYCODE_CAMERA) and volume keys
 *   strictly while on the camera viewfinder route.
 * - Accepts zero-permission ACTION_SEND image intakes directly into Studio and bounded L1 imports.
 */
open class MainActivity : ComponentActivity() {

    companion object {
        private const val MAX_JSON_OR_CUBE_BYTES = 8 * 1024 * 1024
        private const val MAX_PLUGIN_ZIP_BYTES = 24 * 1024 * 1024
    }

    open val isSecureCamera: Boolean = false
    open val allowExternalIntentNavigation: Boolean = true

    private val viewModel: KameraViewModel by viewModels()
    private var hasCameraPermission by mutableStateOf(false)
    private var startRoute by mutableStateOf(Routes.CAMERA)
    private var pendingRoute by mutableStateOf<String?>(null)
    private var activeRoute by mutableStateOf(Routes.CAMERA)

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    open fun openUnlocked(route: String) {
        sanitizeExternalRoute(route)?.let { pendingRoute = it }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleLock.wrap(newBase))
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

        handleIncomingIntent(intent, isInitialLaunch = true)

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
                    val backStackEntry by navController.currentBackStackEntryAsState()
                    LaunchedEffect(backStackEntry?.destination?.route) {
                        activeRoute = backStackEntry?.destination?.route ?: Routes.CAMERA
                    }
                    LaunchedEffect(pendingRoute) {
                        val target = pendingRoute ?: return@LaunchedEffect
                        if (navController.currentDestination?.route != target) {
                            navController.navigate(target) { launchSingleTop = true }
                        }
                        pendingRoute = null
                    }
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
        setIntent(intent)
        handleIncomingIntent(intent, isInitialLaunch = false)
    }

    private fun handleIncomingIntent(intent: Intent?, isInitialLaunch: Boolean) {
        if (intent == null || !allowExternalIntentNavigation) return

        val requestedRoute = sanitizeExternalRoute(intent.getStringExtra("route"))
        if (requestedRoute != null) {
            if (isInitialLaunch) startRoute = requestedRoute else pendingRoute = requestedRoute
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
                    if (isInitialLaunch) startRoute = Routes.STUDIO else pendingRoute = Routes.STUDIO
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
                    if (isInitialLaunch) startRoute = Routes.STUDIO else pendingRoute = Routes.STUDIO
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                lifecycleScope.launch {
                    val importResult = withContext(Dispatchers.IO) {
                        val displayName = resolveDisplayName(uri) ?: uri.lastPathSegment.orEmpty()
                        val lowerName = displayName.lowercase()
                        val mime = contentResolver.getType(uri).orEmpty().lowercase()
                        val maxBytes = if (lowerName.endsWith(".agentcam.zip")) {
                            MAX_PLUGIN_ZIP_BYTES
                        } else {
                            MAX_JSON_OR_CUBE_BYTES
                        }
                        val bytes = readUriBytesBounded(contentResolver, uri, maxBytes) ?: return@withContext null
                        Triple(displayName, mime, bytes)
                    } ?: return@launch

                    val (name, mime, bytes) = importResult
                    val lower = name.lowercase()
                    when {
                        lower.endsWith(".agentcam.zip") -> viewModel.importPluginPackZip(bytes)
                        lower.endsWith(".cube") -> viewModel.importCubeLutBytes(name, bytes)
                        lower.endsWith(".json") || mime.contains("json") -> {
                            viewModel.importRecipeJson(bytes.toString(Charsets.UTF_8))
                        }
                    }
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun readUriBytesBounded(resolver: ContentResolver, uri: Uri, maxBytes: Int): ByteArray? =
        runCatching {
            resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return@use null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull()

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
        if (activeRoute != Routes.CAMERA || !viewModel.settings.value.hardwareShutterAndVolumeKeys) {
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
        if (activeRoute == Routes.CAMERA &&
            keyCode == KeyEvent.KEYCODE_FOCUS &&
            viewModel.settings.value.hardwareShutterAndVolumeKeys
        ) {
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
