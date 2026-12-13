package dev.ocodex

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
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
import dev.ocodex.engine.AgentClockScheduler
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.ui.OpencodeXViewModel
import dev.ocodex.ui.chat.OpencodeChatScreen
import dev.ocodex.ui.theme.OpencodeXTheme
import kotlin.system.exitProcess

class MainActivity : ComponentActivity() {
  private val viewModel: OpencodeXViewModel by viewModels()

  private val notificationPermissionLauncher =
      registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        viewModel.refreshAgentClockPermissions()
      }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applyClockWakeWindowFlags(intent)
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

    handleClockIntent(intent)

    setContent {
      val state by viewModel.uiState.collectAsStateWithLifecycle()
      val exitRequested by viewModel.exitRequested.collectAsStateWithLifecycle()
      LaunchedEffect(exitRequested) {
        if (exitRequested) {
          finishAffinity()
          exitProcess(0)
        }
      }
      val minimizeRequested by viewModel.minimizeRequested.collectAsStateWithLifecycle()
      LaunchedEffect(minimizeRequested) {
        if (minimizeRequested) {
          viewModel.consumeMinimizeRequest()
          moveTaskToBack(true)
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

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    applyClockWakeWindowFlags(intent)
    handleClockIntent(intent)
  }

  override fun onResume() {
    super.onResume()
    viewModel.refreshAgentClockPermissions()
  }

  private fun applyClockWakeWindowFlags(intent: Intent?) {
    val fromClock = intent?.getBooleanExtra(AgentClockScheduler.EXTRA_WAKE_FROM_CLOCK, false) == true
    if (!fromClock) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(
          WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
              WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
      )
    }
  }

  private fun handleClockIntent(intent: Intent?) {
    val clockId = intent?.getStringExtra(AgentClockScheduler.EXTRA_CLOCK_ID).orEmpty()
    if (clockId.isNotBlank()) {
      viewModel.handleAgentClockWakeFromActivity(clockId)
    }
  }
}
