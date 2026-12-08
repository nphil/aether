package net.nateshome.thermal

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import net.nateshome.thermal.ui.gallery.GalleryScreen
import net.nateshome.thermal.ui.live.LiveViewportScreen
import net.nateshome.thermal.ui.settings.SettingsScreen
import net.nateshome.thermal.ui.themes.ThemesScreen
import net.nateshome.thermal.ui.theme.LocalIsDarkTheme
import net.nateshome.thermal.ui.theme.ThermalTheme

enum class AppDestination {
    LIVE,
    GALLERY,
    THEMES,
    SETTINGS
}

class MainActivity : ComponentActivity() {

    private val viewModel: ThermalViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val maxRefreshHz = preferHighestRefreshRate()

        setContent {
            val settings by viewModel.settings.collectAsState()
            val lifecycleOwner = LocalLifecycleOwner.current

            DisposableEffect(lifecycleOwner, maxRefreshHz) {
                viewModel.attachLifecycleOwner(lifecycleOwner, maxRefreshHz)
                onDispose { viewModel.attachLifecycleOwner(null, maxRefreshHz) }
            }

            ThermalTheme(settings = settings) {
                val isDark = LocalIsDarkTheme.current
                LaunchedEffect(isDark) {
                    applyImmersiveFullscreen(isDark)
                }

                ThermalAppShell(viewModel = viewModel, displayHz = maxRefreshHz)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBarsImmersive()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val s = viewModel.settings.value
        viewModel.usbCoordinator.refreshConnection(s.rootZeroTapUsb, s.rootRtThreadPriority)
    }

    private fun applyImmersiveFullscreen(isDark: Boolean) {
        val style = if (isDark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        hideSystemBarsImmersive()
    }

    private fun hideSystemBarsImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun preferHighestRefreshRate(): Int {
        return runCatching {
            val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null
            @Suppress("DEPRECATION")
            val activeDisp = disp ?: windowManager.defaultDisplay
            val modes = activeDisp?.supportedModes ?: return@runCatching 120
            val best = modes.maxByOrNull { it.refreshRate } ?: return@runCatching 120
            val attrs = window.attributes
            attrs.preferredDisplayModeId = best.modeId
            attrs.preferredRefreshRate = best.refreshRate
            window.attributes = attrs
            best.refreshRate.toInt()
        }.getOrDefault(120)
    }
}

@Composable
private fun ThermalAppShell(viewModel: ThermalViewModel, displayHz: Int) {
    var currentDest by rememberSaveable { mutableStateOf(AppDestination.LIVE) }
    val statusMsg by viewModel.statusMessage.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val camPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPerm = granted
        if (granted) {
            val s = viewModel.settings.value
            viewModel.attachLifecycleOwner(lifecycleOwner, displayHz)
            if (s.msxMode == 0) {
                viewModel.updateSettings { it.copy(msxMode = 1) }
            }
        }
    }

    BackHandler(enabled = currentDest != AppDestination.LIVE) {
        currentDest = AppDestination.LIVE
    }

    LaunchedEffect(statusMsg) {
        val m = statusMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(m)
        viewModel.clearStatusMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentDest) {
                AppDestination.LIVE -> LiveViewportScreen(
                    viewModel = viewModel,
                    hasCameraPermission = hasCameraPerm,
                    onRequestCameraPermission = { camPermLauncher.launch(Manifest.permission.CAMERA) },
                    onOpenGallery = { currentDest = AppDestination.GALLERY },
                    onOpenThemes = { currentDest = AppDestination.THEMES },
                    onOpenSettings = { currentDest = AppDestination.SETTINGS },
                    modifier = Modifier.fillMaxSize()
                )
                AppDestination.GALLERY -> GalleryScreen(
                    viewModel = viewModel,
                    onBackToLive = { currentDest = AppDestination.LIVE },
                    modifier = Modifier.fillMaxSize()
                )
                AppDestination.THEMES -> ThemesScreen(
                    viewModel = viewModel,
                    onBackToLive = { currentDest = AppDestination.LIVE },
                    modifier = Modifier.fillMaxSize()
                )
                AppDestination.SETTINGS -> SettingsScreen(
                    viewModel = viewModel,
                    onBackToLive = { currentDest = AppDestination.LIVE },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
