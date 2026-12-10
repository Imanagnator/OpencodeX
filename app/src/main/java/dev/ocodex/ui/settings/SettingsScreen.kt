package dev.ocodex.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.BuildConfig
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.AgentIconBadge
import dev.ocodex.ui.chat.ConfirmDialog
import dev.ocodex.ui.chat.IconButtonLike
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily

/**
 * Separated Settings windows modeled on a dedicated two-pane layout:
 * - Left pane: active category header + dedicated scrollable configuration window
 * - Right rail: vertical category tabs (extensible for future sections)
 */
enum class SettingsCategory(
    val id: String,
    val railLabel: String,
    val windowTitle: String,
    val windowSubtitle: String,
) {
  APP_SETTINGS(
      id = "app_settings",
      railLabel = "App\nSettings",
      windowTitle = "App Settings",
      windowSubtitle = "theme · agent · system · exit",
  ),
  OPENCODE(
      id = "opencode",
      railLabel = "OpenCode",
      windowTitle = "OpenCode",
      windowSubtitle = "engine · server · keys · logs",
  ),
  BYOAK_HARNESS(
      id = "byoak_harness",
      railLabel = "Harness\nBYOAK",
      windowTitle = "BYOAK Harness",
      windowSubtitle = "agents · key pools · models",
  ),
}

@Composable
fun SettingsScreen(
    state: ChatUiState,
    initialCategory: SettingsCategory = SettingsCategory.APP_SETTINGS,
    onDismiss: () -> Unit,
    onOpenSetup: () -> Unit,
    onStartEngine: () -> Unit,
    onStopEngine: () -> Unit,
    onRestartEngine: () -> Unit,
    onReconnect: () -> Unit,
    onSetTheme: (AppThemeMode) -> Unit,
    onSetAgentMode: (AgentMode) -> Unit,
    onSetByoakProvider: (String) -> Unit,
    onSetByoakModel: (String) -> Unit,
    onFetchByoakModels: () -> Unit,
    onSaveRemoteUrl: (String) -> Unit,
    onSaveRemotePassword: (String) -> Unit,
    onAddApiKey: (String, String) -> Unit,
    onAddCustomProvider: (String, String, String, String, String) -> Unit,
    onRemoveCustomProvider: (String) -> Unit,
    onReplayIntro: () -> Unit,
    onDeleteCredential: (String) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onResetAll: () -> Unit,
    onExitApp: () -> Unit,
    onAddHarnessProfile: (name: String, providerId: String, customBaseUrl: String, providerType: String) -> Unit,
    onDeleteHarnessProfile: (String) -> Unit,
    onSelectHarnessProfile: (String) -> Unit,
    onSetHarnessProfileName: (String, String) -> Unit,
    onSetHarnessProfileProvider: (String, String) -> Unit,
    onSetHarnessProfileCustomBaseUrl: (String, String) -> Unit,
    onSetHarnessProfileModel: (String, String) -> Unit,
    onFetchHarnessProfileModels: (String) -> Unit,
    onAddHarnessKey: (String, String) -> Unit,
    onRemoveHarnessKey: (String, Int) -> Unit,
    onSetHarnessSystemPrompt: (String, String) -> Unit,
    onSetHarnessToolsEnabled: (String, Boolean) -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var selectedCategory by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
  var confirmReset by rememberSaveable { mutableStateOf(false) }
  var confirmExit by rememberSaveable { mutableStateOf(false) }

  Box(
      modifier =
          Modifier.fillMaxSize()
              .background(palette.bg)
              .statusBarsPadding()
              .navigationBarsPadding(),
  ) {
    Row(modifier = Modifier.fillMaxSize()) {
      // ── Left: Dedicated window for the chosen Settings category ──
      Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
        // Window header ("whatever chosen will be written here")
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .background(palette.surface)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          CategoryGlyph(category = selectedCategory, active = true, size = 28.dp)
          Spacer(Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
                text = selectedCategory.windowTitle,
                style =
                    TextStyle(
                        fontFamily = PlusJakartaFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                    ),
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("settings_active_title"),
            )
            Text(
                text = selectedCategory.windowSubtitle,
                style = MonoPillStyle,
                color = palette.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
          }
          IconButtonLike(
              onClick = onDismiss,
              modifier = Modifier.testTag("settings_close_button"),
          ) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = "Close settings",
                tint = palette.textDim,
                modifier = Modifier.size(20.dp),
            )
          }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))

        // Dedicated scrollable window body per category
        key(selectedCategory) {
          Column(
              modifier =
                  Modifier.weight(1f)
                      .fillMaxWidth()
                      .verticalScroll(rememberScrollState())
                      .padding(horizontal = 14.dp, vertical = 10.dp),
          ) {
            when (selectedCategory) {
              SettingsCategory.APP_SETTINGS -> {
                AppSettingsPane(
                    state = state,
                    onSetTheme = onSetTheme,
                    onSetAgentMode = onSetAgentMode,
                    onOpenCategory = { selectedCategory = it },
                    onReplayIntro = onReplayIntro,
                    onRequestReset = { confirmReset = true },
                    onRequestExit = { confirmExit = true },
                )
              }
              SettingsCategory.OPENCODE -> {
                OpenCodeSettingsPane(
                    state = state,
                    onOpenSetup = onOpenSetup,
                    onStartEngine = onStartEngine,
                    onStopEngine = onStopEngine,
                    onRestartEngine = onRestartEngine,
                    onReconnect = onReconnect,
                    onSaveRemoteUrl = onSaveRemoteUrl,
                    onSaveRemotePassword = onSaveRemotePassword,
                    onAddApiKey = onAddApiKey,
                    onAddCustomProvider = onAddCustomProvider,
                    onRemoveCustomProvider = onRemoveCustomProvider,
                    onDeleteCredential = onDeleteCredential,
                    onCopyLogs = onCopyLogs,
                    onClearLogs = onClearLogs,
                )
              }
              SettingsCategory.BYOAK_HARNESS -> {
                ByoakHarnessSettingsPane(
                    state = state,
                    onSetAgentMode = onSetAgentMode,
                    onAddProfile = onAddHarnessProfile,
                    onDeleteProfile = onDeleteHarnessProfile,
                    onSelectProfile = onSelectHarnessProfile,
                    onSetProfileName = onSetHarnessProfileName,
                    onSetProfileProvider = onSetHarnessProfileProvider,
                    onSetProfileCustomBaseUrl = onSetHarnessProfileCustomBaseUrl,
                    onSetProfileModel = onSetHarnessProfileModel,
                    onFetchProfileModels = onFetchHarnessProfileModels,
                    onAddKey = onAddHarnessKey,
                    onRemoveKey = onRemoveHarnessKey,
                    onSetSystemPrompt = onSetHarnessSystemPrompt,
                    onSetToolsEnabled = onSetHarnessToolsEnabled,
                    onSetByoakProvider = onSetByoakProvider,
                    onSetByoakModel = onSetByoakModel,
                    onFetchByoakModels = onFetchByoakModels,
                )
              }
            }
            Spacer(Modifier.height(18.dp))
          }
        }
      }

      // ── Vertical separator ──
      Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(palette.border))

      // ── Right: Vertical category rail (matches user's sketch) ──
      Column(
          modifier =
              Modifier.width(94.dp)
                  .fillMaxHeight()
                  .background(palette.surface)
                  .testTag("settings_right_rail"),
          horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        SettingsCategory.entries.forEach { category ->
          val active = selectedCategory == category
          val bg by
              animateColorAsState(
                  targetValue = if (active) palette.surface3 else Color.Transparent,
                  label = "settingsTabBg",
              )
          Box(
              modifier =
                  Modifier.fillMaxWidth()
                      .height(84.dp)
                      .background(bg)
                      .clickable { selectedCategory = category }
                      .testTag("settings_tab_${category.id}"),
          ) {
            if (active) {
              Box(
                  modifier =
                      Modifier.align(Alignment.CenterStart)
                          .width(3.dp)
                          .fillMaxHeight()
                          .background(palette.accent),
              )
            }
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
              CategoryGlyph(category = category, active = active, size = 28.dp)
              Spacer(Modifier.height(6.dp))
              Text(
                  text = category.railLabel,
                  style =
                      TextStyle(
                          fontFamily = PlusJakartaFamily,
                          fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                          fontSize = 11.sp,
                          lineHeight = 13.5.sp,
                          textAlign = TextAlign.Center,
                      ),
                  color = if (active) palette.text else palette.muted,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
              )
            }
          }
          Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))
        }

        // Open space below tabs (ready for future dedicated settings sections)
        Spacer(Modifier.weight(1f))

        Text(
            text = "v${BuildConfig.VERSION_NAME}",
            style =
                TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 9.5.sp,
                    textAlign = TextAlign.Center,
                ),
            color = palette.faint,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
        )
      }
    }

    if (confirmReset) {
      ConfirmDialog(
          title = "Reset everything?",
          body = "Workspace setting, theme, API keys and setup state are erased from this device. The engine files stay installed.",
          confirmLabel = "Reset",
          danger = true,
          onDismiss = { confirmReset = false },
          onConfirm = {
            confirmReset = false
            onResetAll()
          },
      )
    }
    if (confirmExit) {
      ConfirmDialog(
          title = "Exit OpencodeX?",
          body =
              "The local engine, Go bridge, notification and the app process are all " +
                  "stopped — the app closes completely. Your workspace, chats and API keys stay saved on the device.",
          confirmLabel = "Exit",
          danger = true,
          onDismiss = { confirmExit = false },
          onConfirm = {
            confirmExit = false
            onExitApp()
          },
      )
    }
  }
}

@Composable
private fun CategoryGlyph(
    category: SettingsCategory,
    active: Boolean,
    size: androidx.compose.ui.unit.Dp,
) {
  val palette = LocalOpencodePalette.current
  when (category) {
    SettingsCategory.APP_SETTINGS -> {
      Box(
          modifier =
              Modifier.size(size)
                  .clip(CircleShape)
                  .background(if (active) palette.accentSoftStrong else palette.surface2)
                  .border(1.dp, if (active) palette.accent else palette.border, CircleShape),
          contentAlignment = Alignment.Center,
      ) {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = "App Settings",
            tint = if (active) palette.accent else palette.muted,
            modifier = Modifier.size(16.dp),
        )
      }
    }
    SettingsCategory.OPENCODE -> {
      AgentIconBadge(
          agentMode = AgentMode.OPENCODE,
          size = size,
          cornerRadius = 9.dp,
          borderColor = if (active) palette.accent else palette.border,
          borderWidth = if (active) 1.5.dp else 1.dp,
      )
    }
    SettingsCategory.BYOAK_HARNESS -> {
      AgentIconBadge(
          agentMode = AgentMode.BYOAK_HARNESS,
          size = size,
          cornerRadius = 9.dp,
          borderColor = if (active) palette.accent else palette.border,
          borderWidth = if (active) 1.5.dp else 1.dp,
      )
    }
  }
}
