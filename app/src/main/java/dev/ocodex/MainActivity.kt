package dev.ocodex

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.ui.OpencodeXViewModel
import dev.ocodex.ui.chat.OpencodeChatScreen
import dev.ocodex.ui.theme.OpencodeXTheme
import kotlin.system.exitProcess

class MainActivity : ComponentActivity() {
  private val viewModel: OpencodeXViewModel by viewModels()

  private val notificationPermissionLauncher =
      registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        // Foreground service continues running cleanly even if notification permission is declined
      }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted =
          ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
              PackageManager.PERMISSION_GRANTED
      if (!granted) {
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    }

    setContent {
      val state by viewModel.uiState.collectAsStateWithLifecycle()
      // v4.3.0: Exit button handshake — by the time this flag is set, the
      // ViewModel has already stopped the in-flight reply, the SSE stream, the
      // local engine (bridge SIGTERM also shuts OpenCode down), the foreground
      // service and its notification. Finish the task and end the process so
      // nothing keeps running in the background.
      val exitRequested by viewModel.exitRequested.collectAsStateWithLifecycle()
      LaunchedEffect(exitRequested) {
        if (exitRequested) {
          finishAffinity()
          exitProcess(0)
        }
      }
      val themeMode = state.providerConfig.themeMode
      val systemDark = isSystemInDarkTheme()
      val useDark =
          when (themeMode) {
            AppThemeMode.DARK, AppThemeMode.AMOLED, AppThemeMode.STUDIO -> true
            AppThemeMode.LIGHT -> false
            AppThemeMode.SYSTEM -> systemDark
          }

      LaunchedEffect(useDark) {
        val style =
            if (useDark) SystemBarStyle.dark(Color.TRANSPARENT)
            else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
      }

      OpencodeXTheme(themeMode = themeMode) {
        OpencodeChatScreen(viewModel = viewModel)
      }
    }
  }
}
