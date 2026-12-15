package app.tunestream

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private var batteryRestricted by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        // Re-read on every return, so the notice goes once the user has changed the setting.
        batteryRestricted = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Draw behind the system bars with light icons; the screens pad themselves by the safe-drawing insets.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        History.load(this)
        setContent {
            var showHistory by rememberSaveable { mutableStateOf(false) }
            BackHandler(enabled = showHistory) { showHistory = false }
            val state by ListenService.state.collectAsStateWithLifecycle()
            // A session is long and the phone sits on the table: keep the screen on while listening.
            // The flag is window-scoped, so leaving the app or stopping releases it; the lock button still works.
            val listening = state is ListenState.Listening
            DisposableEffect(listening) {
                if (listening) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            val history by History.entries.collectAsStateWithLifecycle()
            val permissions = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
                if (granted[Manifest.permission.RECORD_AUDIO] == true) ListenService.start(this)
            }
            val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            TunestreamTheme {
                if (showHistory) HistoryScreen(history, onBack = { showHistory = false }, onClearDay = { History.remove(it) })
                else TunestreamScreen(
                    state = state,
                    history = history,
                    version = BuildConfig.VERSION_NAME,
                    onStart = { if (micGranted) ListenService.start(this) else ask.launch(permissions.toTypedArray()) },
                    onStop = { ListenService.stop(this) },
                    onOpenHistory = { showHistory = true },
                    batteryRestricted = batteryRestricted,
                    // The system list, not the direct request dialog: that one needs a permission Play restricts.
                    onBatterySettings = { runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } },
                )
            }
        }
    }
}
