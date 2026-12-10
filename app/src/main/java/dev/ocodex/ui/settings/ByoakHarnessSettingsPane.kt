package dev.ocodex.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.BuildConfig
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.ByoakHarnessProfile
import dev.ocodex.engine.EngineState
import dev.ocodex.engine.LogLevel
import dev.ocodex.engine.RuntimeEnvironment
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.AgentIconBadge
import dev.ocodex.ui.chat.AgentModeCard
import dev.ocodex.ui.chat.ByoakTargetPicker
import dev.ocodex.ui.chat.ConnectionIndicatorState
import dev.ocodex.ui.chat.IconButtonLike
import dev.ocodex.ui.chat.PrimaryButton
import dev.ocodex.ui.chat.SecondaryButton
import dev.ocodex.ui.chat.SettingsSection
import dev.ocodex.ui.chat.colorFor
import dev.ocodex.ui.chat.maskKey
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily

/**
 * Dedicated BYOAK Harness Agent configuration window — strictly holds ALL BYOAK features:
 * - Local BYOAK bridge runtime status
 * - Up to 4 independent BYOAK Harness agents (12-key rotating pools, dynamic models, tools, prompts)
 * - BYOAK Direct Chat (plain streaming fallback)
 * - Saved BYOAK provider API keys & custom OpenAI-compatible BYOAK endpoints
 */
@Composable
fun ByoakHarnessSettingsPane(
    state: ChatUiState,
    onSetAgentMode: (AgentMode) -> Unit,
    onAddProfile: (name: String, providerId: String, customBaseUrl: String, providerType: String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onSelectProfile: (String) -> Unit,
    onSetProfileName: (String, String) -> Unit,
    onSetProfileProvider: (String, String) -> Unit,
    onSetProfileCustomBaseUrl: (String, String) -> Unit,
    onSetProfileModel: (String, String) -> Unit,
    onFetchProfileModels: (String) -> Unit,
    onAddKey: (String, String) -> Unit,
    onRemoveKey: (String, Int) -> Unit,
    onSetSystemPrompt: (String, String) -> Unit,
    onSetToolsEnabled: (String, Boolean) -> Unit,
    onSetByoakProvider: (String) -> Unit,
    onSetByoakModel: (String) -> Unit,
    onFetchByoakModels: () -> Unit,
    onAddApiKey: (String, String) -> Unit,
    onRemoveApiKey: (String) -> Unit,
    onAddCustomProvider: (String, String, String, String, String) -> Unit,
    onRemoveCustomProvider: (String) -> Unit,
    onCopyHarnessLogs: () -> Unit,
    onClearHarnessLogs: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var selectedId by rememberSaveable { mutableStateOf("") }
  var newAgentName by rememberSaveable { mutableStateOf("") }
  var newAgentProvider by rememberSaveable { mutableStateOf("anthropic") }
  var newAgentBaseUrl by rememberSaveable { mutableStateOf("") }
  var newAgentDialect by rememberSaveable { mutableStateOf("openai") }
  var newKey by rememberSaveable { mutableStateOf("") }

  // BYOAK Direct / shared provider key fields
  var directKeyProvider by rememberSaveable { mutableStateOf("openai") }
  var directKeyValue by rememberSaveable { mutableStateOf("") }
  var showDirectKey by rememberSaveable { mutableStateOf(false) }

  // Custom BYOAK OpenAI-compatible endpoint fields
  var customId by rememberSaveable { mutableStateOf("") }
  var customName by rememberSaveable { mutableStateOf("") }
  var customBaseUrl by rememberSaveable { mutableStateOf("") }
  var customApiKey by rememberSaveable { mutableStateOf("") }
  var showCustomKey by rememberSaveable { mutableStateOf(false) }
  var customModels by rememberSaveable { mutableStateOf("") }

  LaunchedEffect(state.harnessProfiles.size, state.activeHarnessProfileId) {
    if (selectedId.isBlank() || state.harnessProfiles.none { it.id == selectedId }) {
      selectedId = state.activeHarnessProfileId.ifBlank { state.harnessProfiles.firstOrNull()?.id.orEmpty() }
    }
  }

  val selected = state.harnessProfiles.firstOrNull { it.id == selectedId }
  val isHarnessActive = state.providerConfig.agentMode == AgentMode.BYOAK_HARNESS

  val bridgeIndicator =
      when {
        state.engine.state is EngineState.Running -> ConnectionIndicatorState.CONNECTED
        state.engine.state is EngineState.Starting || state.setup.isRunning -> ConnectionIndicatorState.CONNECTING
        else -> ConnectionIndicatorState.DISCONNECTED
      }
  val bridgeStatusLabel =
      when (bridgeIndicator) {
        ConnectionIndicatorState.CONNECTED -> "Bridge connected (127.0.0.1:${BuildConfig.BRIDGE_PORT})"
        ConnectionIndicatorState.CONNECTING -> "Bridge connecting…"
        ConnectionIndicatorState.DISCONNECTED -> "Bridge disconnected"
      }

  // ── Mode activation banner ──
  if (!isHarnessActive) {
    PrimaryButton(
        label = "Activate BYOAK Harness in chat",
        enabled = true,
        onClick = { onSetAgentMode(AgentMode.BYOAK_HARNESS) },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
  }

  // ── BYOAK Bridge status card ──
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface2)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(modifier = Modifier.size(9.dp).background(bridgeIndicator.colorFor(palette), CircleShape))
    Spacer(Modifier.width(9.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
          text = bridgeStatusLabel,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Text(
          text = "Independent agent loop · 12-key pools · up to 4 parallel agents",
          style = MonoPillStyle,
          color = palette.muted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
      )
    }
  }

  // ── Harness Agent profiles ──
  SettingsSection("Harness agents (${state.harnessProfiles.size}/${ByoakHarnessProfile.MAX_PROFILES})")
  if (state.harnessProfiles.isEmpty()) {
    Text(
        text = "No BYOAK agents yet — create your first one below.",
        style = MonoPillStyle,
        color = palette.amber,
    )
  }
  state.harnessProfiles.forEach { profile ->
    val active = profile.id == state.activeHarnessProfileId
    val busy = profile.id in state.harnessBusy
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (selectedId == profile.id) palette.accentSoft.copy(alpha = 0.65f) else palette.surface2)
                .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(11.dp))
                .clickable { selectedId = profile.id }
                .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        AgentIconBadge(
            agentMode = AgentMode.BYOAK_HARNESS,
            size = 22.dp,
            cornerRadius = 6.dp,
            borderColor = if (busy) palette.green else palette.border,
        )
        Text(
            text = profile.displayName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (active) palette.text else palette.textDim,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (busy) {
          Box(modifier = Modifier.size(7.dp).background(palette.green, CircleShape))
        }
        IconButtonLike(onClick = { onDeleteProfile(profile.id) }, enabled = !busy) {
          Icon(
              Icons.Outlined.Delete,
              contentDescription = "Delete agent ${profile.displayName}",
              tint = palette.faint,
              modifier = Modifier.size(14.dp),
          )
        }
      }
      Text(
          text =
              buildString {
                append(profile.providerId)
                if (profile.model.isNotBlank()) append(" · ").append(profile.model)
                append(" · ").append(profile.keyCount).append("/").append(ByoakHarnessProfile.MAX_KEYS).append(" keys")
                if (!profile.toolsEnabled) append(" · tools off")
              },
          style = MonoPillStyle,
          color = palette.muted,
          modifier = Modifier.padding(top = 3.dp),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
      )
      if (active) {
        Text(
            text = "active in chat",
            style = MonoPillStyle,
            color = palette.green,
            modifier = Modifier.padding(top = 3.dp),
        )
      } else {
        TextButton(onClick = { onSelectProfile(profile.id) }, enabled = !busy) {
          Text("Use in chat", color = palette.accent)
        }
      }
    }
  }

  // ── Create new harness agent ──
  SettingsSection("New BYOAK agent")
  OutlinedTextField(
      value = newAgentName,
      onValueChange = { newAgentName = it },
      singleLine = true,
      placeholder = { Text("name (e.g. Coder, Researcher)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth(),
  )
  Text(text = "Provider", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 8.dp))
  Spacer(Modifier.height(5.dp))
  val providers = RuntimeEnvironment.HARNESS_PROVIDER_BASE_URLS.keys.toList() + listOf("custom")
  providers.chunked(3).forEach { row ->
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
      row.forEach { provider ->
        val active = newAgentProvider == provider
        Box(
            modifier =
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) palette.accentSoft else palette.surface2)
                    .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                    .clickable { newAgentProvider = provider }
                    .padding(horizontal = 6.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
          Text(
              text = provider,
              style = MonoPillStyle,
              color = if (active) palette.accent else palette.textDim,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
      }
      if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
    }
  }
  if (newAgentProvider == "custom") {
    OutlinedTextField(
        value = newAgentBaseUrl,
        onValueChange = { newAgentBaseUrl = it },
        singleLine = true,
        placeholder = { Text("http://192.168.1.10:11434/v1", color = palette.faint) },
        textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    Text(text = "API dialect", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
      listOf("anthropic" to "Anthropic", "openai" to "OpenAI").forEach { (id, label) ->
        val active = newAgentDialect == id
        Box(
            modifier =
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) palette.accentSoft else palette.surface2)
                    .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                    .clickable { newAgentDialect = id }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
          Text(text = label, style = MonoPillStyle, color = if (active) palette.accent else palette.textDim)
        }
      }
    }
  }
  PrimaryButton(
      label = "Add agent",
      enabled = newAgentName.isNotBlank() && (newAgentProvider != "custom" || newAgentBaseUrl.isNotBlank()),
      onClick = {
        onAddProfile(newAgentName, newAgentProvider, newAgentBaseUrl, newAgentDialect)
        newAgentName = ""
        newAgentBaseUrl = ""
        selectedId = ""
      },
      modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
  )

  // ── Selected harness agent editor ──
  if (selected != null) {
    val pid = selected.id
    SettingsSection("Configure · ${selected.displayName}")

    Text(text = "Name", style = MonoPillStyle, color = palette.muted)
    var nameField by rememberSaveable(pid) { mutableStateOf(selected.name) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      OutlinedTextField(
          value = nameField,
          onValueChange = { nameField = it },
          singleLine = true,
          textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 13.sp, color = palette.text),
          modifier = Modifier.weight(1f),
      )
      TextButton(onClick = { onSetProfileName(pid, nameField) }, enabled = nameField.trim() != selected.name) {
        Text("Save", color = palette.accent)
      }
    }

    Text(text = "Provider", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 10.dp))
    Spacer(Modifier.height(5.dp))
    providers.chunked(3).forEach { row ->
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
        row.forEach { provider ->
          val active = selected.providerId == provider
          Box(
              modifier =
                  Modifier.weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (active) palette.accentSoft else palette.surface2)
                      .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                      .clickable { onSetProfileProvider(pid, provider) }
                      .padding(horizontal = 6.dp, vertical = 7.dp),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = provider,
                style = MonoPillStyle,
                color = if (active) palette.accent else palette.textDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
    if (selected.providerId == "custom") {
      var baseUrlField by rememberSaveable(pid) { mutableStateOf(selected.customBaseUrl) }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = baseUrlField,
            onValueChange = { baseUrlField = it },
            singleLine = true,
            placeholder = { Text("base URL", color = palette.faint) },
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onSetProfileCustomBaseUrl(pid, baseUrlField) }, enabled = baseUrlField.trim() != selected.customBaseUrl) {
          Text("Save", color = palette.accent)
        }
      }
    }

    // Dynamic model fetcher
    Text(text = "Model", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 10.dp))
    val options = state.harnessModelOptions[pid].orEmpty()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
      Text(
          text = selected.model.ifBlank { "(none yet)" },
          style = MonoPillStyle,
          color = palette.textDim,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
      )
      SecondaryButton(
          label = if (options.isEmpty()) "Fetch" else "Refresh",
          icon = Icons.Outlined.Refresh,
          enabled = true,
          onClick = { onFetchProfileModels(pid) },
      )
    }
    if (options.isNotEmpty()) {
      Column(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(top = 6.dp)
                  .heightIn(max = 160.dp)
                  .clip(RoundedCornerShape(10.dp))
                  .background(palette.surface2)
                  .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                  .verticalScroll(rememberScrollState()),
      ) {
        options.forEach { id ->
          val active = selected.model == id
          Row(
              modifier =
                  Modifier.fillMaxWidth()
                      .clickable { onSetProfileModel(pid, id) }
                      .padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
                text = id,
                style = MonoPillStyle,
                color = if (active) palette.accent else palette.textDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (active) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent, modifier = Modifier.size(14.dp))
          }
        }
      }
    } else {
      var manualModel by rememberSaveable(pid) { mutableStateOf("") }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
        OutlinedTextField(
            value = manualModel,
            onValueChange = { manualModel = it },
            singleLine = true,
            placeholder = { Text("model ID (e.g. claude-sonnet-4-5)", color = palette.faint) },
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
              onSetProfileModel(pid, manualModel)
              manualModel = ""
            },
            enabled = manualModel.isNotBlank(),
        ) {
          Text("Use", color = palette.accent)
        }
      }
    }

    // 12-key rotating pool (+ icon)
    Text(
        text = "API key pool (${selected.keyCount}/${ByoakHarnessProfile.MAX_KEYS}) — auto-rotates on rate limit",
        style = MonoPillStyle,
        color = palette.muted,
        modifier = Modifier.padding(top = 12.dp),
    )
    selected.keys.forEachIndexed { index, key ->
      Row(
          modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Filled.Key, contentDescription = null, tint = palette.muted, modifier = Modifier.size(13.dp))
        Text(
            text = "Key ${index + 1} — ${maskKey(key)}",
            style = MonoPillStyle,
            color = palette.textDim,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButtonLike(onClick = { onRemoveKey(pid, index) }) {
          Icon(Icons.Outlined.Delete, contentDescription = "Remove key ${index + 1}", tint = palette.faint, modifier = Modifier.size(14.dp))
        }
      }
    }
    if (selected.keyCount >= ByoakHarnessProfile.MAX_KEYS) {
      Text(
          text = "Key pool is full (12 keys).",
          style = MonoPillStyle,
          color = palette.amber,
          modifier = Modifier.padding(top = 4.dp),
      )
    } else {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.padding(top = 6.dp),
      ) {
        var showNewKey by rememberSaveable { mutableStateOf(false) }
        OutlinedTextField(
            value = newKey,
            onValueChange = { newKey = it },
            singleLine = true,
            placeholder = { Text("paste API key #${selected.keyCount + 1}", color = palette.faint) },
            textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
            visualTransformation = if (showNewKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
              IconButtonLike(onClick = { showNewKey = !showNewKey }) {
                Icon(
                    Icons.Outlined.Visibility,
                    contentDescription = if (showNewKey) "Hide key" else "Show key",
                    tint = palette.muted,
                    modifier = Modifier.size(17.dp),
                )
              }
            },
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier =
                Modifier.size(44.dp)
                    .clip(CircleShape)
                    .background(if (newKey.isNotBlank()) palette.accentSoft else palette.surface2)
                    .border(1.dp, if (newKey.isNotBlank()) palette.accent else palette.border, CircleShape)
                    .clickable(enabled = newKey.isNotBlank()) {
                      onAddKey(pid, newKey)
                      newKey = ""
                    },
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              Icons.Outlined.Add,
              contentDescription = "Add API key",
              tint = if (newKey.isNotBlank()) palette.accent else palette.faint,
              modifier = Modifier.size(20.dp),
          )
        }
      }
    }

    // System prompt
    Text(text = "System prompt (optional)", style = MonoPillStyle, color = palette.muted, modifier = Modifier.padding(top = 12.dp))
    var promptField by rememberSaveable(pid) { mutableStateOf(selected.systemPrompt) }
    OutlinedTextField(
        value = promptField,
        onValueChange = { promptField = it },
        minLines = 2,
        maxLines = 5,
        placeholder = { Text("leave empty for built-in coding-agent prompt", color = palette.faint) },
        textStyle = TextStyle(fontFamily = PlusJakartaFamily, fontSize = 12.5.sp, color = palette.text),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    TextButton(onClick = { onSetSystemPrompt(pid, promptField) }, enabled = promptField.trim() != selected.systemPrompt) {
      Icon(Icons.Filled.Check, contentDescription = null, tint = palette.textDim, modifier = Modifier.size(14.dp))
      Text("  Save prompt", color = palette.textDim)
    }

    // Tools toggle
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "Agent tools",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.text,
        )
        Text(
            text = "bash · read · write · edit · glob · grep · todos",
            style = MonoPillStyle,
            color = palette.faint,
        )
      }
      Switch(checked = selected.toolsEnabled, onCheckedChange = { onSetToolsEnabled(pid, it) })
    }
  }

  // ── BYOAK Direct Chat (preserved opt-in plain chat mode) ──
  SettingsSection("BYOAK direct chat (plain, no tools)")
  AgentModeCard(
      title = "BYOAK direct chat",
      body = "Stream straight from an OpenAI-compatible provider key without agent tools.",
      active = state.providerConfig.agentMode == AgentMode.BYOAK_DIRECT,
      palette = palette,
      onClick = { onSetAgentMode(AgentMode.BYOAK_DIRECT) },
  )
  if (state.providerConfig.agentMode == AgentMode.BYOAK_DIRECT) {
    Spacer(Modifier.height(10.dp))
    ByoakTargetPicker(
        state = state,
        palette = palette,
        onSetByoakProvider = onSetByoakProvider,
        onSetByoakModel = onSetByoakModel,
        onFetchByoakModels = onFetchByoakModels,
    )
  }

  // ── Saved BYOAK Provider API Keys (for BYOAK Direct Chat & shared provider auth) ──
  SettingsSection("BYOAK provider API keys")
  Text(
      text = "Bring-your-own API keys stored locally on this device for BYOAK Direct Chat and provider auth.",
      style = MonoPillStyle,
      color = palette.faint,
  )
  Spacer(Modifier.height(8.dp))
  val wellKnownProviders =
      listOf("openai", "groq", "deepseek", "xai", "mistral", "together", "openrouter", "gemini", "anthropic")
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    wellKnownProviders.chunked(3).forEach { row ->
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        row.forEach { provider ->
          val active = directKeyProvider == provider
          Box(
              modifier =
                  Modifier.weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (active) palette.accentSoft else palette.surface2)
                      .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                      .clickable { directKeyProvider = provider }
                      .padding(horizontal = 6.dp, vertical = 7.dp),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = provider,
                style = MonoPillStyle,
                color = if (active) palette.accent else palette.textDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (row.size < 3) repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
  OutlinedTextField(
      value = directKeyValue,
      onValueChange = { directKeyValue = it },
      singleLine = true,
      placeholder = { Text("paste $directKeyProvider API key", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      visualTransformation = if (showDirectKey) VisualTransformation.None else PasswordVisualTransformation(),
      trailingIcon = {
        IconButtonLike(onClick = { showDirectKey = !showDirectKey }) {
          Icon(
              Icons.Outlined.Visibility,
              contentDescription = if (showDirectKey) "Hide key" else "Show key",
              tint = palette.muted,
              modifier = Modifier.size(17.dp),
          )
        }
      },
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  PrimaryButton(
      label = "Save BYOAK key",
      enabled = directKeyValue.isNotBlank(),
      onClick = {
        onAddApiKey(directKeyProvider, directKeyValue)
        directKeyValue = ""
      },
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  val savedByoakKeys =
      listOf(
          "openai" to state.providerConfig.openAiApiKey,
          "groq" to state.providerConfig.groqApiKey,
          "deepseek" to state.providerConfig.deepseekApiKey,
          "xai" to state.providerConfig.xaiApiKey,
          "mistral" to state.providerConfig.mistralApiKey,
          "together" to state.providerConfig.togetherApiKey,
          "openrouter" to state.providerConfig.openRouterApiKey,
          "gemini" to state.providerConfig.geminiApiKey,
          "anthropic" to state.providerConfig.anthropicApiKey,
      ).filter { it.second.isNotBlank() }
  if (savedByoakKeys.isNotEmpty()) {
    Text(
        text = "${savedByoakKeys.size} saved BYOAK key(s) · isolated from OpenCode",
        style = MonoPillStyle,
        color = palette.muted,
        modifier = Modifier.padding(top = 8.dp),
    )
    savedByoakKeys.forEach { (provider, key) ->
      Row(
          modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Filled.Key, contentDescription = null, tint = palette.green, modifier = Modifier.size(13.dp))
        Text(
            text = "$provider — ${maskKey(key)}",
            style = MonoPillStyle,
            color = palette.textDim,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButtonLike(onClick = { onRemoveApiKey(provider) }) {
          Icon(
              Icons.Outlined.Delete,
              contentDescription = "Remove $provider BYOAK key",
              tint = palette.faint,
              modifier = Modifier.size(14.dp),
          )
        }
      }
    }
  }

  // ── Custom OpenAI-compatible BYOAK endpoints ──
  SettingsSection("Custom BYOAK API endpoints")
  Text(
      text = "Add any custom OpenAI-compatible gateway (Ollama, LM Studio, vLLM, self-hosted) for BYOAK.",
      style = MonoPillStyle,
      color = palette.faint,
  )
  Spacer(Modifier.height(8.dp))
  OutlinedTextField(
      value = customId,
      onValueChange = { customId = it },
      singleLine = true,
      placeholder = { Text("provider id (e.g. my-gateway)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth(),
  )
  OutlinedTextField(
      value = customName,
      onValueChange = { customName = it },
      singleLine = true,
      placeholder = { Text("display name (e.g. My Gateway)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  OutlinedTextField(
      value = customBaseUrl,
      onValueChange = { customBaseUrl = it },
      singleLine = true,
      placeholder = { Text("http://192.168.1.10:11434/v1", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  OutlinedTextField(
      value = customApiKey,
      onValueChange = { customApiKey = it },
      singleLine = true,
      placeholder = { Text("API key (optional for local)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      visualTransformation = if (showCustomKey) VisualTransformation.None else PasswordVisualTransformation(),
      trailingIcon = {
        IconButtonLike(onClick = { showCustomKey = !showCustomKey }) {
          Icon(
              Icons.Outlined.Visibility,
              contentDescription = if (showCustomKey) "Hide key" else "Show key",
              tint = palette.muted,
              modifier = Modifier.size(17.dp),
          )
        }
      },
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  OutlinedTextField(
      value = customModels,
      onValueChange = { customModels = it },
      placeholder = { Text("model IDs (comma separated)", color = palette.faint) },
      textStyle = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 12.5.sp, color = palette.text),
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
  )
  PrimaryButton(
      label = "Save custom endpoint",
      enabled = customId.isNotBlank() && customBaseUrl.isNotBlank() && customModels.isNotBlank(),
      onClick = {
        onAddCustomProvider(customId.trim(), customName.trim(), customBaseUrl.trim(), customApiKey.trim(), customModels.trim())
        customId = ""
        customName = ""
        customBaseUrl = ""
        customApiKey = ""
        customModels = ""
      },
      modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
  )
  state.customProviders.forEach { provider ->
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surface2)
                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "${provider.name}  ·  ${provider.id}",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text =
                buildString {
                  append(provider.baseUrl)
                  append(" · ")
                  append(if (provider.hasApiKey) "key set" else "no key")
                  if (provider.modelIds.isNotEmpty()) {
                    append(" · ")
                    append(provider.modelIds.take(2).joinToString(", "))
                    if (provider.modelIds.size > 2) append(" +${provider.modelIds.size - 2}")
                  }
                },
            style = MonoPillStyle,
            color = palette.faint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
      }
      IconButtonLike(onClick = { onRemoveCustomProvider(provider.id) }) {
        Icon(
            Icons.Outlined.Delete,
            contentDescription = "Remove provider ${provider.id}",
            tint = palette.faint,
            modifier = Modifier.size(14.dp),
        )
      }
    }
  }

  // ── Dedicated BYOAK Harness Logs (isolated from OpenCode engine logs) ──
  SettingsSection("BYOAK harness logs (${state.harnessLogs.size})")
  if (state.harnessLogs.isNotEmpty()) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.codeBg)
                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
      state.harnessLogs.takeLast(80).forEach { entry ->
        Text(
            text = "[${entry.level.name.take(1)}] ${entry.message}",
            style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 9.5.sp, lineHeight = 13.sp),
            color =
                when (entry.level) {
                  LogLevel.ERROR -> palette.red
                  LogLevel.WARN -> palette.amber
                  LogLevel.STDOUT -> palette.textDim
                  LogLevel.INFO -> palette.muted
                },
        )
      }
    }
  } else {
    Text(
        text = "No BYOAK harness logs recorded yet. Runs, tool calls, model fetches, and key rotations appear here.",
        style = MonoPillStyle,
        color = palette.faint,
    )
  }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
    SecondaryButton(
        label = "Copy logs",
        icon = Icons.Outlined.ContentCopy,
        onClick = onCopyHarnessLogs,
        modifier = Modifier.weight(1f),
    )
    SecondaryButton(
        label = "Clear",
        icon = Icons.Outlined.Close,
        onClick = onClearHarnessLogs,
        modifier = Modifier.weight(1f),
    )
  }
}
