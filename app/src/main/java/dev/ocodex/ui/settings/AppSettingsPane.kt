package dev.ocodex.ui.settings

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.ocodex.BuildConfig
import dev.ocodex.engine.AgentClockScheduler
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.AppThemeMode
import dev.ocodex.engine.EdgeVoiceInfo
import dev.ocodex.engine.OfflineNeuralTtsManager
import dev.ocodex.engine.OfflineNeuralVoice
import dev.ocodex.engine.OfflineTtsCatalogState
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.AgentIconBadge
import dev.ocodex.ui.chat.SettingsSection
import dev.ocodex.ui.chat.colorFor
import dev.ocodex.ui.chat.resolveConnectionIndicator
import dev.ocodex.ui.theme.AmoledBg
import dev.ocodex.ui.theme.DarkAccent
import dev.ocodex.ui.theme.DarkBg
import dev.ocodex.ui.theme.LightAccent
import dev.ocodex.ui.theme.LightBg
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily
import dev.ocodex.ui.theme.StudioAccent
import dev.ocodex.ui.theme.StudioBg

/**
 * Dedicated App Settings window: theme customization, active agent overview,
 * AI autonomy & Agent Clock controls, Android background/alarm permissions,
 * system status & diagnostics summary, onboarding tour, reset, and full exit.
 */
@Composable
fun AppSettingsPane(
    state: ChatUiState,
    onSetTheme: (AppThemeMode) -> Unit,
    onSetAgentMode: (AgentMode) -> Unit,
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
    onOpenCategory: (SettingsCategory) -> Unit,
    onReplayIntro: () -> Unit,
    onRequestReset: () -> Unit,
    onRequestExit: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val context = LocalContext.current
  val connInfo = resolveConnectionIndicator(state)
  val connColor = connInfo.state.colorFor(palette)
  val cfg = state.providerConfig
  val perms = state.clockPermissions
  var showVoicePicker by rememberSaveable { mutableStateOf(false) }
  var voicePickerInitialTab by rememberSaveable { mutableStateOf(0) }
  var showLicenseDialog by rememberSaveable { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    onRefreshOfflineTts()
  }

  // ── Appearance / Theme ──
  SettingsSection("Theme & appearance")
  Text(
      text = "Default is Dark Gray & White (Max AI style). Switch anytime to match your taste.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
    AppThemeMode.entries.forEach { mode ->
      val active = state.providerConfig.themeMode == mode
      val (bgSwatch, fgSwatch) = themeSwatches(mode)
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .testTag("theme_option_${mode.wireValue}")
                  .clip(RoundedCornerShape(11.dp))
                  .background(if (active) palette.accentSoft else palette.surface2)
                  .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(11.dp))
                  .clickable { onSetTheme(mode) }
                  .padding(horizontal = 11.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        // Two-tone swatch showing background + primary accent
        Box(
            modifier =
                Modifier.size(26.dp)
                    .clip(CircleShape)
                    .background(bgSwatch)
                    .border(1.5.dp, palette.borderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
          Box(modifier = Modifier.size(10.dp).background(fgSwatch, CircleShape))
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = mode.displayName,
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
              color = if (active) palette.text else palette.textDim,
          )
          Text(
              text = mode.description,
              style = MonoPillStyle,
              color = palette.muted,
          )
        }
        if (active) {
          Icon(
              Icons.Filled.Check,
              contentDescription = "Active theme",
              tint = palette.accent,
              modifier = Modifier.size(16.dp),
          )
        }
      }
    }
  }

  // ── Active Agent System ──
  SettingsSection("Active agent system")
  Text(
      text = "You can also switch between OpenCode and BYOAK Harness anytime from the top-center logo switch on the chat screen.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  AgentSwitchCard(
      agentMode = AgentMode.OPENCODE,
      title = "OpenCode (default)",
      subtitle = "Local coding engine · tools, files, git, free models",
      active = state.providerConfig.agentMode == AgentMode.OPENCODE,
      onClick = { onSetAgentMode(AgentMode.OPENCODE) },
      onConfigure = { onOpenCategory(SettingsCategory.OPENCODE) },
  )
  Spacer(Modifier.height(7.dp))
  AgentSwitchCard(
      agentMode = AgentMode.BYOAK_HARNESS,
      title = "BYOAK Harness Agent",
      subtitle =
          state.activeHarnessProfile?.let {
            "${it.displayName} · ${it.model.ifBlank { "no model" }} · ${it.keyCount}/12 keys"
          } ?: "Multi-key agentic tool loop with your own API keys",
      active = state.providerConfig.agentMode == AgentMode.BYOAK_HARNESS,
      onClick = { onSetAgentMode(AgentMode.BYOAK_HARNESS) },
      onConfigure = { onOpenCategory(SettingsCategory.BYOAK_HARNESS) },
  )
  Spacer(Modifier.height(7.dp))
  val githubActive = state.cloudWorkspace.isGitHubModeActive
  val repoLocked = state.cloudWorkspace.repoLocked
  val cloudLoggedIn = state.cloudWorkspace.connected || cfg.githubLogin.isNotBlank()
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(13.dp))
              .background(palette.surface)
              .border(
                  width = 1.dp,
                  color = if (githubActive) palette.green.copy(alpha = 0.6f) else palette.border,
                  shape = RoundedCornerShape(13.dp),
              )
              .clickable { onOpenCategory(SettingsCategory.GITHUB) }
              .padding(horizontal = 12.dp, vertical = 10.dp)
              .testTag("app_settings_github_cloud_card"),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Box(
        modifier =
            Modifier.size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (githubActive) palette.green.copy(alpha = 0.16f) else palette.surface2),
        contentAlignment = Alignment.Center,
    ) {
      Icon(
          imageVector = if (githubActive) Icons.Outlined.CloudDone else Icons.Outlined.CloudQueue,
          contentDescription = null,
          tint = if (githubActive) palette.green else palette.accent,
          modifier = Modifier.size(18.dp),
      )
    }
    Column(modifier = Modifier.weight(1f)) {
      Text(
          text = "GitHub Workspace",
          style =
              TextStyle(
                  fontFamily = PlusJakartaFamily,
                  fontWeight = FontWeight.SemiBold,
                  fontSize = 13.5.sp,
              ),
          color = palette.text,
      )
      Text(
          text =
              when {
                githubActive ->
                    "GitHub Workspace ON · Locked to ${state.cloudWorkspace.lockedRepoFullName}"
                repoLocked ->
                    "Local Workspace ON · Ready to switch (${state.cloudWorkspace.lockedRepoFullName})"
                cloudLoggedIn ->
                    "Connected as @${state.cloudWorkspace.githubLogin.ifBlank { cfg.githubLogin }} · Tap to pick & lock repo"
                else -> "1-tap Local/GitHub toggle · Repo lock · Actions CI · API meter"
              },
          style = MonoPillStyle,
          color = if (githubActive) palette.green else palette.muted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
        text = "Open",
        style = MonoPillStyle,
        color = palette.accent,
    )
  }

  // ── AI Autonomy & Agent Clock ──
  SettingsSection("AI autonomy & Agent Clock")
  Text(
      text = "Control whether the AI can close OpencodeX (with a 5-second cancel countdown) and how Deep Sleep / Light Sleep wake-ups run.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
    SettingToggleRow(
        title = "Allow AI to close app",
        subtitle = "When a task finishes or on abuse, shows a 5s cancellable banner before closing.",
        checked = cfg.allowAgentAppClose,
        onCheckedChange = onSetAllowAgentAppClose,
        testTag = "toggle_allow_ai_close",
    )
    SettingToggleRow(
        title = "Enable Agent Clock",
        subtitle = "Allows scheduled Deep Sleep alarm wake-ups and Light Sleep local job watchers.",
        checked = cfg.agentClockEnabled,
        onCheckedChange = onSetAgentClockEnabled,
        testTag = "toggle_agent_clock",
    )
    SettingToggleRow(
        title = "Auto-run wake prompts in background",
        subtitle = "If you are using another app when an alarm fires, run the prompt via foreground service.",
        checked = cfg.agentClockAutoRunBackground,
        onCheckedChange = onSetAgentClockAutoRunBackground,
        testTag = "toggle_clock_bg_autorun",
    )
    SettingToggleRow(
        title = "Full-screen alarm wake when locked",
        subtitle = "Turns screen on and opens OpencodeX over the lock screen like an alarm clock.",
        checked = cfg.agentClockAllowFullScreen,
        onCheckedChange = onSetAgentClockAllowFullScreen,
        testTag = "toggle_clock_fullscreen",
    )
    SettingToggleRow(
        title = "Agent Clock alarm sound",
        subtitle = "Off by default so AI automation wakes silently without waking you. Turn on to ring aloud.",
        checked = cfg.agentClockSoundEnabled,
        onCheckedChange = onSetAgentClockSoundEnabled,
        testTag = "toggle_clock_sound",
    )
  }

  // ── Voice & Read Aloud (Online Microsoft + Downloadable Native Offline Neural) ──
  SettingsSection("Voice & Read Aloud (Neural TTS)")
  val activeOfflineVoice =
      remember(cfg.ttsVoiceShortName) {
        if (OfflineNeuralTtsManager.isOfflineVoiceKey(cfg.ttsVoiceShortName)) {
          val cleanId = OfflineNeuralTtsManager.stripPrefix(cfg.ttsVoiceShortName)
          OfflineNeuralTtsManager.CATALOG.firstOrNull { it.id == cleanId }
        } else null
      }
  val activeVoice =
      remember(state.ttsVoices, cfg.ttsVoiceShortName, activeOfflineVoice) {
        if (activeOfflineVoice != null) {
          EdgeVoiceInfo(
              shortName = activeOfflineVoice.voiceKey,
              friendlyName = activeOfflineVoice.displayName,
              locale = activeOfflineVoice.locale,
              gender = activeOfflineVoice.gender,
          )
        } else {
          state.ttsVoices.firstOrNull { it.shortName == cfg.ttsVoiceShortName }
              ?: EdgeVoiceInfo(cfg.ttsVoiceShortName, cfg.ttsVoiceShortName, "en-US", "")
        }
      }
  val offlineState = state.offlineTts
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 11.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    val previewKey = "preview_${activeVoice.shortName}"
    val isTestingActive = state.ttsSpeakingMessageId == previewKey
    val isLoadingActive = state.ttsLoadingMessageId == previewKey
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          Icons.AutoMirrored.Outlined.VolumeUp,
          contentDescription = null,
          tint = if (activeOfflineVoice != null) palette.green else palette.accent,
          modifier = Modifier.size(18.dp),
      )
      Spacer(Modifier.width(8.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = activeVoice.displayName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text =
                when {
                  isLoadingActive && activeOfflineVoice != null -> "Synthesizing native offline neural audio…"
                  isLoadingActive -> "Connecting to Microsoft Neural TTS…"
                  isTestingActive && state.ttsUsingOfflineFallback -> "Fallback · ${state.ttsEngineLabel.ifBlank { "Device voice" }}"
                  isTestingActive -> "Playing via ${state.ttsEngineLabel.ifBlank { "Neural TTS" }}"
                  activeOfflineVoice != null ->
                      "${activeOfflineVoice.languageLabel} · 100% Native Offline Neural"
                  state.ttsEngineLabel.isNotBlank() && !state.ttsUsingOfflineFallback ->
                      "${activeVoice.languageLabel} · Ready (${state.ttsEngineLabel})"
                  else -> "${activeVoice.languageLabel} · ${state.ttsVoices.size} online + ${OfflineNeuralTtsManager.CATALOG.size} offline neural voices"
                },
            style = MonoPillStyle,
            color =
                when {
                  state.ttsUsingOfflineFallback && state.ttsLastError != null -> palette.amber
                  activeOfflineVoice != null || (isTestingActive && !state.ttsUsingOfflineFallback) -> palette.green
                  else -> palette.muted
                },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
      }
      TextButton(
          onClick = {
            if (isTestingActive || isLoadingActive) {
              onStopTts()
            } else if (activeOfflineVoice != null) {
              onPreviewOfflineTtsVoice(activeOfflineVoice)
            } else {
              onPreviewTtsVoice(activeVoice)
            }
          },
          modifier = Modifier.testTag("test_active_tts_voice"),
      ) {
        Text(
            text = if (isTestingActive || isLoadingActive) "Stop" else "Test",
            style = MonoPillStyle,
            color = if (isTestingActive || isLoadingActive) palette.red else palette.textDim,
            fontWeight = FontWeight.SemiBold,
        )
      }
      TextButton(
          onClick = {
            voicePickerInitialTab = if (activeOfflineVoice != null) 1 else 0
            onLoadTtsVoices(false)
            onRefreshOfflineTts()
            showVoicePicker = true
          },
          modifier = Modifier.testTag("open_tts_voice_picker"),
      ) {
        Text("Choose", style = MonoPillStyle, color = palette.accent, fontWeight = FontWeight.SemiBold)
      }
    }

    // Native Offline Neural Voice quick download bar
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(palette.bg)
                .border(
                    1.dp,
                    if (offlineState.installedVoiceIds.isNotEmpty()) palette.green.copy(alpha = 0.45f)
                    else palette.border,
                    RoundedCornerShape(9.dp),
                )
                .clickable {
                  voicePickerInitialTab = 1
                  onRefreshOfflineTts()
                  showVoicePicker = true
                }
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("open_offline_neural_voices"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
          Icons.Outlined.Download,
          contentDescription = null,
          tint = if (offlineState.installedVoiceIds.isNotEmpty()) palette.green else palette.accent,
          modifier = Modifier.size(16.dp),
      )
      Spacer(Modifier.width(8.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "Offline Natural Neural Voices (Sherpa-ONNX)",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text =
                when {
                  offlineState.downloadingId != null ->
                      offlineState.statusMessage.ifBlank { "Downloading neural voice…" }
                  offlineState.installedVoiceIds.isNotEmpty() ->
                      String.format(
                          java.util.Locale.US,
                          "%d downloaded (%.1f MB) · works 100%% without internet",
                          offlineState.installedVoiceIds.size,
                          offlineState.totalDiskMb,
                      )
                  else -> "Download natural neural voices (~20 MB each) to speak 100% natively offline"
                },
            style = MonoPillStyle,
            color = if (offlineState.installedVoiceIds.isNotEmpty()) palette.green else palette.muted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(Modifier.width(6.dp))
      Text(
          text = if (offlineState.installedVoiceIds.isNotEmpty()) "Manage →" else "Download →",
          style = MonoPillStyle,
          color = palette.accent,
          fontWeight = FontWeight.SemiBold,
      )
    }

    if (offlineState.downloadingId != null) {
      LinearProgressIndicator(
          progress = { offlineState.downloadProgress.coerceIn(0f, 1f) },
          modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
          color = palette.accent,
          trackColor = palette.bg,
      )
    }

    if (!state.ttsLastError.isNullOrBlank()) {
      Text(
          text = "Neural TTS fallback reason: ${state.ttsLastError}",
          style = MonoPillStyle,
          color = palette.amber,
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(7.dp))
                  .background(palette.bg)
                  .border(1.dp, palette.amber.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                  .padding(horizontal = 8.dp, vertical = 5.dp)
                  .testTag("tts_diagnostic_banner"),
      )
    }
    Text(
        text = "Speech speed",
        style = MonoPillStyle,
        color = palette.muted,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
      listOf(-20 to "0.8x", 0 to "1.0x", 20 to "1.2x", 40 to "1.4x").forEach { (ratePct, label) ->
        val selected = cfg.ttsRatePercent == ratePct
        Box(
            modifier =
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(if (selected) palette.accentSoft else palette.bg)
                    .border(1.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(8.dp))
                    .clickable { onSetTtsRatePercent(ratePct) }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
                    .testTag("tts_rate_$ratePct"),
        ) {
          Text(
              text = label,
              style = MonoPillStyle,
              color = if (selected) palette.accent else palette.textDim,
              fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
          )
        }
      }
    }
  }

  if (showVoicePicker) {
    EdgeVoicePickerDialog(
        initialTab = voicePickerInitialTab,
        voices = state.ttsVoices,
        offlineState = state.offlineTts,
        selectedShortName = cfg.ttsVoiceShortName,
        loading = state.ttsVoicesLoading,
        speakingId = state.ttsSpeakingMessageId,
        loadingId = state.ttsLoadingMessageId,
        usingOfflineFallback = state.ttsUsingOfflineFallback,
        engineLabel = state.ttsEngineLabel,
        lastError = state.ttsLastError,
        onRefresh = {
          onLoadTtsVoices(true)
          onRefreshOfflineTts()
        },
        onSelect = { voice ->
          onSetTtsVoice(voice.shortName)
          showVoicePicker = false
        },
        onSelectOffline = { offlineVoice ->
          onSetTtsVoice(offlineVoice.voiceKey)
          showVoicePicker = false
        },
        onPreview = onPreviewTtsVoice,
        onPreviewOffline = onPreviewOfflineTtsVoice,
        onDownloadOffline = onDownloadOfflineTtsVoice,
        onDeleteOffline = onDeleteOfflineTtsVoice,
        onStopPreview = onStopTts,
        onDismiss = {
          onStopTts()
          showVoicePicker = false
        },
    )
  }

  Spacer(Modifier.height(8.dp))
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 11.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(7.dp),
  ) {
    Text(
        text = "Max autonomous wake-up chain",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = palette.text,
    )
    Text(
        text = "Caps how many back-to-back clocks the AI can schedule on its own to protect battery & API quota.",
        style = MonoPillStyle,
        color = palette.muted,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
      listOf(1, 3, 5, 10).forEach { cap ->
        val selected = cfg.agentClockMaxChain == cap
        Box(
            modifier =
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(if (selected) palette.accentSoft else palette.bg)
                    .border(1.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(8.dp))
                    .clickable { onSetAgentClockMaxChain(cap) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("chain_cap_$cap"),
        ) {
          Text(
              text = "${cap}x",
              style = MonoPillStyle,
              color = if (selected) palette.accent else palette.textDim,
              fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
          )
        }
      }
    }
    TextButton(onClick = onOpenAgentClockPanel) {
      Icon(Icons.Outlined.Alarm, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
      Text("  Open Agent Clock panel →", style = MonoPillStyle, color = palette.accent)
    }
  }

  // ── Background & Alarm Permissions ──
  SettingsSection("Background & alarm permissions")
  Text(
      text = "Grant these so Light Sleep local jobs keep running while you use other apps and Deep Sleep alarms wake out of Doze.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(8.dp))
  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
    PermissionCheckRow(
        title = "Unrestricted background",
        subtitle = "Prevents Android from killing Light Sleep local commands while you switch apps",
        granted = perms.batteryUnrestricted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.batteryOptimizationIntent(context)) },
    )
    PermissionCheckRow(
        title = "Exact alarms & reminders",
        subtitle = "Lets Deep Sleep Agent Clocks wake accurately even after full app close",
        granted = perms.exactAlarmGranted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.exactAlarmSettingsIntent(context)) },
    )
    PermissionCheckRow(
        title = "Full-screen alarm wake",
        subtitle = "Turns screen on and displays OpencodeX when locked",
        granted = perms.fullScreenIntentGranted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.fullScreenIntentSettingsIntent(context)) },
    )
    PermissionCheckRow(
        title = "Notifications",
        subtitle = "Required for Agent Clock alerts and background service status",
        granted = perms.notificationsGranted,
        onClick = { launchSystemIntent(context, AgentClockScheduler.notificationSettingsIntent(context)) },
    )
    PermissionCheckRow(
        title = "Display over other apps (optional)",
        subtitle = "Lets an alarm jump straight to OpencodeX even while using another app",
        granted = perms.overlayGranted,
        optional = true,
        onClick = { launchSystemIntent(context, AgentClockScheduler.overlayPermissionIntent(context)) },
    )
  }
  TextButton(onClick = onRefreshClockPermissions) {
    Icon(Icons.Outlined.Refresh, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
    Text("  Refresh permission status", style = MonoPillStyle, color = palette.textDim)
  }

  // ── Connection & System Info ──
  SettingsSection("App system status")
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(modifier = Modifier.size(9.dp).background(connColor, CircleShape))
      Spacer(Modifier.width(8.dp))
      Text(
          text = "Status: ${connInfo.label}",
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = palette.text,
      )
    }
    Text(
        text = "Green = Connected · Yellow = Connecting · Red = Disconnected",
        style = MonoPillStyle,
        color = palette.faint,
    )
    Spacer(Modifier.height(2.dp))
    Text(
        text = "Version: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        style = MonoPillStyle,
        color = palette.muted,
    )
    Text(
        text = "Package: ${BuildConfig.APPLICATION_ID}",
        style = MonoPillStyle,
        color = palette.muted,
    )
    Text(
        text = "Bridge: 127.0.0.1:${BuildConfig.BRIDGE_PORT}",
        style = MonoPillStyle,
        color = palette.muted,
    )
  }

  // ── Copyright & License ──
  SettingsSection("Copyright & license")
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          Icons.Outlined.Gavel,
          contentDescription = null,
          tint = palette.accent,
          modifier = Modifier.size(16.dp),
      )
      Spacer(Modifier.width(7.dp))
      Text(
          text = "Copyright © 2026 Tamal Mitra",
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = palette.text,
      )
    }
    Text(
        text = "Licensed under GNU AGPL-3.0-or-later. Source disclosure & author attribution required for all forks, derivatives, and hosted deployments.",
        style = MonoPillStyle,
        color = palette.muted,
    )
    TextButton(
        onClick = { showLicenseDialog = true },
        modifier = Modifier.testTag("open_license_dialog_btn"),
    ) {
      Text(
          text = "View License & Attribution Notice →",
          style = MonoPillStyle,
          color = palette.accent,
          fontWeight = FontWeight.SemiBold,
      )
    }
  }

  // ── App Actions ──
  SettingsSection("System & exit")
  TextButton(onClick = onReplayIntro) {
    Icon(Icons.Outlined.Info, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(15.dp))
    Text("  Show intro tour again", color = palette.textDim)
  }
  TextButton(onClick = onRequestReset) {
    Icon(Icons.Outlined.RestartAlt, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
    Text("  Reset all local settings…", color = palette.red)
  }
  TextButton(onClick = onRequestExit) {
    Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, tint = palette.red, modifier = Modifier.size(15.dp))
    Text("  Exit OpencodeX (close everything)", color = palette.red)
  }

  if (showLicenseDialog) {
    LicenseNoticeDialog(onDismiss = { showLicenseDialog = false })
  }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .clickable { onCheckedChange(!checked) }
              .padding(horizontal = 11.dp, vertical = 9.dp)
              .testTag(testTag),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
      Text(
          text = title,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          color = palette.text,
      )
      Text(
          text = subtitle,
          style = MonoPillStyle,
          color = palette.muted,
      )
    }
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors =
            SwitchDefaults.colors(
                checkedThumbColor = palette.onAccent,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.muted,
                uncheckedTrackColor = palette.bg,
            ),
    )
  }
}

@Composable
private fun PermissionCheckRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    optional: Boolean = false,
    onClick: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val pillColor =
      when {
        granted -> palette.green
        optional -> palette.muted
        else -> palette.amber
      }
  val pillLabel =
      when {
        granted -> "Granted"
        optional -> "Optional"
        else -> "Allow"
      }
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 11.dp, vertical = 9.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
      Text(
          text = title,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          color = palette.text,
      )
      Text(
          text = subtitle,
          style = MonoPillStyle,
          color = palette.muted,
      )
    }
    Box(
        modifier =
            Modifier.clip(RoundedCornerShape(8.dp))
                .background(pillColor.copy(alpha = 0.16f))
                .border(1.dp, pillColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
      Text(
          text = pillLabel,
          style = MonoPillStyle,
          color = pillColor,
          fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

private fun launchSystemIntent(context: Context, intent: Intent) {
  runCatching { context.startActivity(intent) }
      .onFailure {
        runCatching { context.startActivity(AgentClockScheduler.appDetailsIntent(context)) }
      }
}

@Composable
private fun AgentSwitchCard(
    agentMode: AgentMode,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit,
    onConfigure: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(if (active) palette.accentSoft else palette.surface2)
              .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(11.dp))
              .clickable(onClick = onClick)
              .padding(horizontal = 11.dp, vertical = 10.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      AgentIconBadge(
          agentMode = agentMode,
          size = 28.dp,
          cornerRadius = 8.dp,
          borderColor = if (active) palette.accent else palette.border,
      )
      Spacer(Modifier.width(9.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
        )
        Text(
            text = subtitle,
            style = MonoPillStyle,
            color = palette.muted,
        )
      }
      if (active) {
        Icon(Icons.Filled.Check, contentDescription = "Active", tint = palette.accent, modifier = Modifier.size(15.dp))
      }
    }
    TextButton(
        onClick = onConfigure,
        modifier = Modifier.padding(top = 2.dp),
    ) {
      Text(
          text = "Open ${if (agentMode == AgentMode.OPENCODE) "OpenCode" else "BYOAK Harness"} settings →",
          style = MonoPillStyle,
          color = palette.accent,
      )
    }
  }
}

private fun themeSwatches(mode: AppThemeMode): Pair<Color, Color> =
    when (mode) {
      AppThemeMode.DARK -> DarkBg to DarkAccent
      AppThemeMode.LIGHT -> LightBg to LightAccent
      AppThemeMode.AMOLED -> AmoledBg to Color.White
      AppThemeMode.STUDIO -> StudioBg to StudioAccent
      AppThemeMode.SYSTEM -> Color(0xFF404040) to Color(0xFFE5E5E5)
    }

@Composable
private fun EdgeVoicePickerDialog(
    initialTab: Int,
    voices: List<EdgeVoiceInfo>,
    offlineState: OfflineTtsCatalogState,
    selectedShortName: String,
    loading: Boolean,
    speakingId: String?,
    loadingId: String?,
    usingOfflineFallback: Boolean,
    engineLabel: String,
    lastError: String?,
    onRefresh: () -> Unit,
    onSelect: (EdgeVoiceInfo) -> Unit,
    onSelectOffline: (OfflineNeuralVoice) -> Unit,
    onPreview: (EdgeVoiceInfo) -> Unit,
    onPreviewOffline: (OfflineNeuralVoice) -> Unit,
    onDownloadOffline: (String) -> Unit,
    onDeleteOffline: (String) -> Unit,
    onStopPreview: () -> Unit,
    onDismiss: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var activeTab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
  var query by rememberSaveable { mutableStateOf("") }

  LaunchedEffect(Unit) {
    if (voices.size < 50) onRefresh()
  }

  val filteredOnline =
      remember(voices, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) voices
        else {
          voices.filter { v ->
            v.displayName.lowercase().contains(q) ||
                v.shortName.lowercase().contains(q) ||
                v.languageLabel.lowercase().contains(q) ||
                v.locale.lowercase().contains(q) ||
                v.gender.lowercase().contains(q)
          }
        }
      }

  val filteredOffline =
      remember(query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) OfflineNeuralTtsManager.CATALOG
        else {
          OfflineNeuralTtsManager.CATALOG.filter { v ->
            v.displayName.lowercase().contains(q) ||
                v.languageLabel.lowercase().contains(q) ||
                v.locale.lowercase().contains(q) ||
                v.gender.lowercase().contains(q)
          }
        }
      }

  Dialog(
      onDismissRequest = onDismiss,
      properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Column(
        modifier =
            Modifier.fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                .padding(14.dp),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = if (activeTab == 0) "Microsoft Online Neural" else "Offline Native Neural",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = palette.text,
          )
          Text(
              text =
                  if (activeTab == 0) {
                    if (loading) "Loading 300+ free voices…"
                    else "${filteredOnline.size} of ${voices.size} voices · tap speaker to preview"
                  } else {
                    "${offlineState.installedVoiceIds.size} of ${OfflineNeuralTtsManager.CATALOG.size} downloaded · Sherpa-ONNX Piper VITS"
                  },
              style = MonoPillStyle,
              color = palette.muted,
          )
        }
        Box(
            modifier =
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRefresh),
            contentAlignment = Alignment.Center,
        ) {
          if (loading) {
            CircularProgressIndicator(strokeWidth = 2.dp, color = palette.accent, modifier = Modifier.size(16.dp))
          } else {
            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh voices", tint = palette.textDim, modifier = Modifier.size(18.dp))
          }
        }
        Spacer(Modifier.width(4.dp))
        Box(
            modifier =
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Outlined.Close, contentDescription = "Close voice picker", tint = palette.textDim, modifier = Modifier.size(18.dp))
        }
      }

      Spacer(Modifier.height(8.dp))

      // 2-Tab Selector: Online Microsoft (300+) | Offline Native (Download)
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .background(palette.bg)
                  .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                  .padding(3.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        listOf(
            0 to "Online (${voices.size})",
            1 to "Offline Native (${offlineState.installedVoiceIds.size}/${OfflineNeuralTtsManager.CATALOG.size})",
        ).forEach { (idx, title) ->
          val selected = activeTab == idx
          Box(
              modifier =
                  Modifier.weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (selected) palette.accentSoft else Color.Transparent)
                      .border(
                          1.dp,
                          if (selected) palette.accent else Color.Transparent,
                          RoundedCornerShape(8.dp),
                      )
                      .clickable { activeTab = idx }
                      .padding(vertical = 7.dp)
                      .testTag("tts_picker_tab_$idx"),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = title,
                style = MonoPillStyle,
                color = if (selected) palette.accent else palette.textDim,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      Spacer(Modifier.height(8.dp))

      if (engineLabel.isNotBlank() || !lastError.isNullOrBlank()) {
        val statusColor =
            when {
              usingOfflineFallback || !lastError.isNullOrBlank() -> palette.amber
              speakingId != null -> palette.green
              else -> palette.accent
            }
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(palette.surface2)
                    .border(1.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(9.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Text(
              text = "Engine: ${engineLabel.ifBlank { "Neural TTS" }}",
              style = MonoPillStyle,
              color = statusColor,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          if (!lastError.isNullOrBlank()) {
            Text(
                text = "Fallback detail: $lastError",
                style = MonoPillStyle,
                color = palette.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
        Spacer(Modifier.height(8.dp))
      }

      if (activeTab == 1) {
        // Offline Engine status & download progress banner
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(palette.surface2)
                    .border(
                        1.dp,
                        if (!offlineState.hasLibCppShared || !offlineState.arm64Supported) palette.amber.copy(alpha = 0.6f)
                        else if (offlineState.engineInstalled) palette.green.copy(alpha = 0.5f)
                        else palette.border,
                        RoundedCornerShape(9.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          val bannerTitle =
              when {
                !offlineState.arm64Supported -> "ARM64 device required for native offline neural TTS"
                !offlineState.hasLibCppShared -> "Base runtime needed: run Runtime Setup once to enable offline synthesis"
                offlineState.downloadingId != null ->
                    offlineState.statusMessage.ifBlank { "Downloading neural voice pack…" }
                offlineState.engineInstalled ->
                    String.format(
                        java.util.Locale.US,
                        "Sherpa-ONNX Engine Ready · %.1f MB used · 100%% offline",
                        offlineState.totalDiskMb,
                    )
                else ->
                    "First voice download also installs the Sherpa-ONNX neural engine (~${OfflineNeuralTtsManager.ENGINE_SIZE_MB} MB once)."
              }
          Text(
              text = bannerTitle,
              style = MonoPillStyle,
              color =
                  when {
                    !offlineState.arm64Supported || !offlineState.hasLibCppShared -> palette.amber
                    offlineState.engineInstalled -> palette.green
                    else -> palette.textDim
                  },
          )
          if (offlineState.downloadingId != null) {
            LinearProgressIndicator(
                progress = { offlineState.downloadProgress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = palette.accent,
                trackColor = palette.bg,
            )
          }
          if (!offlineState.lastError.isNullOrBlank()) {
            Text(
                text = offlineState.lastError,
                style = MonoPillStyle,
                color = palette.red,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
        Spacer(Modifier.height(8.dp))
      }

      // Search box
      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .background(palette.bg)
                  .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                  .padding(horizontal = 10.dp, vertical = 9.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = palette.muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f)) {
          if (query.isEmpty()) {
            Text(
                text =
                    if (activeTab == 0) "Search English, Bengali, Hindi, Japanese, Female, Male…"
                    else "Search English, Hindi, Spanish, French, German, Arabic…",
                style = MaterialTheme.typography.bodySmall,
                color = palette.faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
          BasicTextField(
              value = query,
              onValueChange = { query = it },
              singleLine = true,
              textStyle = TextStyle(color = palette.text, fontSize = 13.sp),
              cursorBrush = SolidColor(palette.accent),
              modifier = Modifier.fillMaxWidth().testTag("tts_voice_search_input"),
          )
        }
        if (query.isNotEmpty()) {
          Icon(
              Icons.Outlined.Close,
              contentDescription = "Clear search",
              tint = palette.muted,
              modifier = Modifier.size(16.dp).clickable { query = "" },
          )
        }
      }

      Spacer(Modifier.height(10.dp))

      if (activeTab == 0) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          items(filteredOnline, key = { it.shortName }) { voice ->
            val active = voice.shortName == selectedShortName
            val previewKey = "preview_${voice.shortName}"
            val isPlaying = speakingId == previewKey
            val isLoadingVoice = loadingId == previewKey

            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) palette.accentSoft else palette.surface2)
                        .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(10.dp))
                        .clickable { onSelect(voice) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = voice.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${voice.languageLabel}${if (voice.gender.isNotBlank()) " · ${voice.gender}" else ""}",
                    style = MonoPillStyle,
                    color = palette.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
              }
              Box(
                  modifier =
                      Modifier.size(34.dp)
                          .clip(CircleShape)
                          .background(if (isPlaying || isLoadingVoice) palette.accentSoft else palette.bg)
                          .border(1.dp, palette.border, CircleShape)
                          .clickable {
                            if (isPlaying || isLoadingVoice) onStopPreview() else onPreview(voice)
                          },
                  contentAlignment = Alignment.Center,
              ) {
                when {
                  isLoadingVoice -> CircularProgressIndicator(strokeWidth = 1.8.dp, color = palette.accent, modifier = Modifier.size(14.dp))
                  isPlaying -> Icon(Icons.Outlined.StopCircle, contentDescription = "Stop preview", tint = palette.accent, modifier = Modifier.size(16.dp))
                  else -> Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = "Preview voice", tint = palette.textDim, modifier = Modifier.size(16.dp))
                }
              }
              if (active) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent, modifier = Modifier.size(16.dp))
              }
            }
          }
        }
      } else {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          items(filteredOffline, key = { it.id }) { voice ->
            val installed = offlineState.installedVoiceIds.contains(voice.id)
            val isDownloadingThis = offlineState.downloadingId == voice.id
            val busyOther = offlineState.downloadingId != null && !isDownloadingThis
            val active = voice.voiceKey == selectedShortName
            val previewKey = "preview_${voice.voiceKey}"
            val isPlaying = speakingId == previewKey
            val isLoadingVoice = loadingId == previewKey

            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) palette.accentSoft else palette.surface2)
                        .border(
                            1.dp,
                            when {
                              active -> palette.accent
                              installed -> palette.green.copy(alpha = 0.45f)
                              else -> palette.border
                            },
                            RoundedCornerShape(10.dp),
                        )
                        .clickable(enabled = installed) { onSelectOffline(voice) }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("offline_voice_row_${voice.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = voice.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active || installed) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        if (installed) "${voice.languageLabel} · ${voice.gender} · Ready offline"
                        else "${voice.languageLabel} · ${voice.gender} · ~${voice.sizeMb} MB",
                    style = MonoPillStyle,
                    color = if (installed) palette.green else palette.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
              }

              if (installed) {
                Box(
                    modifier =
                        Modifier.size(34.dp)
                            .clip(CircleShape)
                            .background(if (isPlaying || isLoadingVoice) palette.accentSoft else palette.bg)
                            .border(1.dp, palette.border, CircleShape)
                            .clickable {
                              if (isPlaying || isLoadingVoice) onStopPreview() else onPreviewOffline(voice)
                            }
                            .testTag("offline_voice_preview_${voice.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                  when {
                    isLoadingVoice -> CircularProgressIndicator(strokeWidth = 1.8.dp, color = palette.accent, modifier = Modifier.size(14.dp))
                    isPlaying -> Icon(Icons.Outlined.StopCircle, contentDescription = "Stop preview", tint = palette.accent, modifier = Modifier.size(16.dp))
                    else -> Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = "Preview offline voice", tint = palette.textDim, modifier = Modifier.size(16.dp))
                  }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier =
                        Modifier.size(34.dp)
                            .clip(CircleShape)
                            .background(palette.bg)
                            .border(1.dp, palette.border, CircleShape)
                            .clickable { onDeleteOffline(voice.id) }
                            .testTag("offline_voice_delete_${voice.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                  Icon(
                      Icons.Outlined.DeleteOutline,
                      contentDescription = "Delete offline voice",
                      tint = palette.red,
                      modifier = Modifier.size(16.dp),
                  )
                }
                if (active) {
                  Spacer(Modifier.width(6.dp))
                  Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent, modifier = Modifier.size(16.dp))
                }
              } else {
                Box(
                    modifier =
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(if (isDownloadingThis) palette.accentSoft else palette.bg)
                            .border(1.dp, if (isDownloadingThis) palette.accent else palette.border, RoundedCornerShape(8.dp))
                            .clickable(enabled = !busyOther && !isDownloadingThis && offlineState.arm64Supported) {
                              onDownloadOffline(voice.id)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("offline_voice_download_${voice.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                  if (isDownloadingThis) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                      CircularProgressIndicator(strokeWidth = 1.8.dp, color = palette.accent, modifier = Modifier.size(13.dp))
                      Text(
                          text = "${(offlineState.downloadProgress * 100).toInt()}%",
                          style = MonoPillStyle,
                          color = palette.accent,
                          fontWeight = FontWeight.SemiBold,
                      )
                    }
                  } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                      Icon(
                          Icons.Outlined.Download,
                          contentDescription = "Download offline voice",
                          tint = if (busyOther || !offlineState.arm64Supported) palette.faint else palette.accent,
                          modifier = Modifier.size(14.dp),
                      )
                      Text(
                          text = "Download",
                          style = MonoPillStyle,
                          color = if (busyOther || !offlineState.arm64Supported) palette.faint else palette.accent,
                          fontWeight = FontWeight.SemiBold,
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
}

@Composable
private fun LicenseNoticeDialog(onDismiss: () -> Unit) {
  val palette = LocalOpencodePalette.current
  Dialog(
      onDismissRequest = onDismiss,
      properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Column(
        modifier =
            Modifier.fillMaxWidth(0.92f)
                .fillMaxHeight(0.76f)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface)
                .border(1.dp, palette.borderStrong, RoundedCornerShape(16.dp))
                .padding(16.dp),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Outlined.Gavel, contentDescription = null, tint = palette.accent, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = "License & Copyright",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = palette.text,
          )
          Text(
              text = "OpencodeX v${BuildConfig.VERSION_NAME} · GNU AGPL-3.0-or-later",
              style = MonoPillStyle,
              color = palette.muted,
          )
        }
        Box(
            modifier = Modifier.size(34.dp).clip(CircleShape).clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Outlined.Close, contentDescription = "Close license dialog", tint = palette.textDim, modifier = Modifier.size(18.dp))
        }
      }
      Spacer(Modifier.height(12.dp))
      Column(
          modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
            text = "Copyright © 2026 Tamal Mitra. All rights reserved.\nOfficial Repository: https://github.com/Imanagnator/OpencodeX",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
        )
        Text(
            text =
                "OpencodeX is free software licensed under the GNU Affero General Public License, Version 3.0 or later (AGPL-3.0-or-later).\n\n" +
                    "Key Legal Conditions (Sections 4, 5, 7(b), and 13):\n" +
                    "• Mandatory Credit: All copyright notices (Copyright © 2026 Tamal Mitra), LICENSE, and NOTICE attributions must be preserved intact in every copy, fork, or binary APK.\n" +
                    "• Strong Copyleft (No Closed-Source Clones): Any modified version or derivative work must also be distributed under GNU AGPL-3.0 with complete corresponding source code.\n" +
                    "• Network / Cloud Disclosure: Hosting a modified bridge or server over a network requires publishing the modified source code under AGPL-3.0.\n" +
                    "• Trademark & Brand Protection: The OpencodeX name, dev.ocodex package ID, and custom logos remain the property of Tamal Mitra. Unofficial forks must rebrand and clearly state \"Based on OpencodeX by Tamal Mitra\".\n\n" +
                    "Full verbatim license text is included in the LICENSE and NOTICE files of the repository.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textDim,
        )
      }
    }
  }
}
