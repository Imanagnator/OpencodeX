package dev.ocodex.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudQueue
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.BuildConfig
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.engine.EdgeVoiceInfo
import dev.ocodex.engine.OfflineNeuralVoice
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
 * - Left pane: active category header (icon + full name + subtitle) + dedicated scrollable window
 * - Right rail: clean icon-only vertical tabs with generous height (extensible for future sections)
 */
enum class SettingsCategory(
    val id: String,
    val windowTitle: String,
    val windowSubtitle: String,
) {
  APP_SETTINGS(
      id = "app_settings",
      windowTitle = "App Settings",
      windowSubtitle = "theme · autonomy · clock · permissions · exit",
  ),
  OPENCODE(
      id = "opencode",
      windowTitle = "OpenCode",
      windowSubtitle = "engine · remote server · credentials · logs",
  ),
  BYOAK_HARNESS(
      id = "byoak_harness",
      windowTitle = "BYOAK Harness",
      windowSubtitle = "agents · key pools · APIs · direct chat",
  ),
  GITHUB(
      id = "github",
      windowTitle = "GitHub Workspace",
      windowSubtitle = "local/github toggle · repo lock · actions · API limits",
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
    onRemoveApiKey: (String) -> Unit,
    onAddCustomProvider: (String, String, String, String, String) -> Unit,
    onRemoveCustomProvider: (String) -> Unit,
    onReplayIntro: () -> Unit,
    onDeleteCredential: (String) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onCopyHarnessLogs: () -> Unit,
    onClearHarnessLogs: () -> Unit,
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
    onSetAllowAgentAppClose: (Boolean) -> Unit,
    onSetAgentClockEnabled: (Boolean) -> Unit,
    onSetAgentClockMaxChain: (Int) -> Unit,
    onSetAgentClockAutoRunBackground: (Boolean) -> Unit,
    onSetAgentClockAllowFullScreen: (Boolean) -> Unit,
    onSetAgentClockSoundEnabled: (Boolean) -> Unit,
    onLoadTtsVoices: (Boolean) -> Unit,
    onSetTtsVoice: (String) -> Unit,
    onSetTtsRatePercent: (Int) -> Unit,
    onPreviewTtsVoice: (EdgeVoiceInfo) -> Unit,
    onPreviewOfflineTtsVoice: (OfflineNeuralVoice) -> Unit,
    onDownloadOfflineTtsVoice: (String) -> Unit,
    onDeleteOfflineTtsVoice: (String) -> Unit,
    onRefreshOfflineTts: () -> Unit,
    onStopTts: () -> Unit,
    onRefreshClockPermissions: () -> Unit,
    onOpenAgentClockPanel: () -> Unit,
    onConnectGitHubCloud: (String, String) -> Unit,
    onRefreshGitHubRepos: () -> Unit,
    onLockGitHubRepo: (String, String) -> Unit,
    onUnlockGitHubRepo: () -> Unit,
    onToggleWorkspaceMode: () -> Unit,
    onSetGitHubPushCooldown: (Int) -> Unit,
    onRefreshCloudWorkspace: () -> Unit,
    onPushToCloudWorkspace: () -> Unit,
    onPullFromCloudWorkspace: () -> Unit,
    onLogoutGitHubCloud: () -> Unit,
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
        // Window header displaying full icon + name + subtitle (64dp tall, flush with top right-rail box)
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .height(64.dp)
                    .background(palette.surface)
                    .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          CategoryGlyph(
              category = selectedCategory,
              active = true,
              size = 30.dp,
              cloudActive = state.cloudWorkspace.isGitHubModeActive,
          )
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
                    onSetAllowAgentAppClose = onSetAllowAgentAppClose,
                    onSetAgentClockEnabled = onSetAgentClockEnabled,
                    onSetAgentClockMaxChain = onSetAgentClockMaxChain,
                    onSetAgentClockAutoRunBackground = onSetAgentClockAutoRunBackground,
                    onSetAgentClockAllowFullScreen = onSetAgentClockAllowFullScreen,
                    onSetAgentClockSoundEnabled = onSetAgentClockSoundEnabled,
                    onLoadTtsVoices = onLoadTtsVoices,
                    onSetTtsVoice = onSetTtsVoice,
                    onSetTtsRatePercent = onSetTtsRatePercent,
                    onPreviewTtsVoice = onPreviewTtsVoice,
                    onPreviewOfflineTtsVoice = onPreviewOfflineTtsVoice,
                    onDownloadOfflineTtsVoice = onDownloadOfflineTtsVoice,
                    onDeleteOfflineTtsVoice = onDeleteOfflineTtsVoice,
                    onRefreshOfflineTts = onRefreshOfflineTts,
                    onStopTts = onStopTts,
                    onRefreshClockPermissions = onRefreshClockPermissions,
                    onOpenAgentClockPanel = {
                      onDismiss()
                      onOpenAgentClockPanel()
                    },
                    onOpenCategory = { selectedCategory = it },
                    onReplayIntro = onReplayIntro,
                    onRequestReset = { confirmReset = true },
                    onRequestExit = { confirmExit = true },
                )
              }
              SettingsCategory.OPENCODE -> {
                OpenCodeSettingsPane(
                    state = state,
                    onSetAgentMode = onSetAgentMode,
                    onOpenSetup = onOpenSetup,
                    onStartEngine = onStartEngine,
                    onStopEngine = onStopEngine,
                    onRestartEngine = onRestartEngine,
                    onReconnect = onReconnect,
                    onSaveRemoteUrl = onSaveRemoteUrl,
                    onSaveRemotePassword = onSaveRemotePassword,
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
                    onAddApiKey = onAddApiKey,
                    onRemoveApiKey = onRemoveApiKey,
                    onAddCustomProvider = onAddCustomProvider,
                    onRemoveCustomProvider = onRemoveCustomProvider,
                    onCopyHarnessLogs = onCopyHarnessLogs,
                    onClearHarnessLogs = onClearHarnessLogs,
                )
              }
              SettingsCategory.GITHUB -> {
                GitHubCloudSettingsPane(
                    state = state,
                    onConnectGitHub = onConnectGitHubCloud,
                    onRefreshGitHubRepos = onRefreshGitHubRepos,
                    onLockGitHubRepo = onLockGitHubRepo,
                    onUnlockGitHubRepo = onUnlockGitHubRepo,
                    onToggleWorkspaceMode = onToggleWorkspaceMode,
                    onSetPushCooldownSeconds = onSetGitHubPushCooldown,
                    onRefreshCloudWorkspace = onRefreshCloudWorkspace,
                    onPushToCloud = onPushToCloudWorkspace,
                    onPullFromCloud = onPullFromCloudWorkspace,
                    onLogoutGitHub = onLogoutGitHubCloud,
                )
              }
            }
            Spacer(Modifier.height(18.dp))
          }
        }
      }

      // ── Vertical separator ──
      Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(palette.border))

      // ── Right: Icon-only vertical category rail (full title lives in left window header) ──
      Column(
          modifier =
              Modifier.width(64.dp)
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
                      .height(64.dp)
                      .background(bg)
                      .semantics {
                        contentDescription = category.windowTitle
                        selected = active
                      }
                      .clickable(role = Role.Tab) { selectedCategory = category }
                      .testTag("settings_tab_${category.id}"),
              contentAlignment = Alignment.Center,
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
            CategoryGlyph(
                category = category,
                active = active,
                size = 38.dp,
                cloudActive = state.cloudWorkspace.isGitHubModeActive,
            )
          }
          Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))
        }

        // Open vertical space below tabs (ready for future dedicated settings sections)
        Spacer(Modifier.weight(1f))

        Text(
            text = "v${BuildConfig.VERSION_NAME}",
            style =
                TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center,
                ),
            color = palette.faint,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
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
    size: Dp,
    cloudActive: Boolean = false,
) {
  val palette = LocalOpencodePalette.current
  val iconInnerSize = if (size >= 36.dp) 20.dp else 16.dp
  val corner = if (size >= 36.dp) 11.dp else 9.dp
  when (category) {
    SettingsCategory.APP_SETTINGS -> {
      Box(
          modifier =
              Modifier.size(size)
                  .clip(CircleShape)
                  .background(if (active) palette.accentSoftStrong else palette.surface2)
                  .border(
                      width = if (active) 1.5.dp else 1.dp,
                      color = if (active) palette.accent else palette.border,
                      shape = CircleShape,
                  ),
          contentAlignment = Alignment.Center,
      ) {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = null,
            tint = if (active) palette.accent else palette.muted,
            modifier = Modifier.size(iconInnerSize),
        )
      }
    }
    SettingsCategory.OPENCODE -> {
      AgentIconBadge(
          agentMode = AgentMode.OPENCODE,
          size = size,
          cornerRadius = corner,
          borderColor = if (active) palette.accent else palette.border,
          borderWidth = if (active) 1.5.dp else 1.dp,
      )
    }
    SettingsCategory.BYOAK_HARNESS -> {
      AgentIconBadge(
          agentMode = AgentMode.BYOAK_HARNESS,
          size = size,
          cornerRadius = corner,
          borderColor = if (active) palette.accent else palette.border,
          borderWidth = if (active) 1.5.dp else 1.dp,
      )
    }
    SettingsCategory.GITHUB -> {
      val tint =
          when {
            active -> palette.accent
            cloudActive -> palette.green
            else -> palette.muted
          }
      Box(
          modifier =
              Modifier.size(size)
                  .clip(CircleShape)
                  .background(if (active) palette.accentSoftStrong else palette.surface2)
                  .border(
                      width = if (active) 1.5.dp else 1.dp,
                      color = if (active) palette.accent else if (cloudActive) palette.green.copy(alpha = 0.6f) else palette.border,
                      shape = CircleShape,
                  ),
          contentAlignment = Alignment.Center,
      ) {
        Icon(
            imageVector = if (cloudActive) Icons.Outlined.CloudDone else Icons.Outlined.CloudQueue,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconInnerSize),
        )
      }
    }
  }
}
