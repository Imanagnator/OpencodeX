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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.engine.CloudWorkflowRun
import dev.ocodex.engine.CloudWorkspaceParser
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.IconButtonLike
import dev.ocodex.ui.chat.PrimaryButton
import dev.ocodex.ui.chat.SecondaryButton
import dev.ocodex.ui.chat.SettingsSection
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily

/**
 * Dedicated GitHub Cloud Workspace configuration window (right below BYOAK Harness):
 * - Encrypted GitHub account login (PAT encrypted at rest via Android Keystore AES-256-GCM)
 * - Automatic main GitHub link detection (strips `/repo` suffixes automatically)
 * - Find-or-create hidden random Cloud Workspace repository (raw repo name is NEVER shown)
 * - Local-only loopback scoped proxy converting PAT -> custom local API key
 *   with hardcoded `contents` + `actions/workflows` permissions only
 * - Push local -> Cloud, Pull source + compiled build artifacts, and Clean Repo Contents
 */
@Composable
fun GitHubCloudSettingsPane(
    state: ChatUiState,
    onConnectGitHub: (pat: String, mainUrl: String) -> Unit,
    onCreateCloudWorkspace: () -> Unit,
    onRefreshCloudWorkspace: () -> Unit,
    onPushToCloud: () -> Unit,
    onPullFromCloud: (autoClean: Boolean) -> Unit,
    onCleanCloudRepo: (pullFirst: Boolean) -> Unit,
    onSetVisibility: (String) -> Unit,
    onSetAutoClean: (Boolean) -> Unit,
    onLogoutGitHub: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val cfg = state.providerConfig
  val cloud = state.cloudWorkspace
  val busy = state.cloudBusy

  var patInput by rememberSaveable { mutableStateOf("") }
  var mainUrlInput by rememberSaveable { mutableStateOf(cfg.githubMainUrl) }
  var showPat by rememberSaveable { mutableStateOf(false) }

  LaunchedEffect(cfg.githubMainUrl) {
    if (mainUrlInput.isBlank() && cfg.githubMainUrl.isNotBlank()) {
      mainUrlInput = cfg.githubMainUrl
    }
  }

  val normalizedPreview = remember(mainUrlInput) { CloudWorkspaceParser.normalizeGitHubOwnerUrl(mainUrlInput) }
  val isLoggedIn = cloud.connected || (cfg.githubPat.isNotBlank() && cfg.githubLogin.isNotBlank())
  val displayLogin = cloud.githubLogin.ifBlank { cfg.githubLogin }
  val displayAccountUrl = cloud.accountUrl.ifBlank { cfg.githubMainUrl }
  val activeVisibility =
      if (cloud.workspaceCreated) cloud.visibility else cfg.githubCloudVisibility

  // ── 1. GitHub Account Login (Encrypted) ──
  SettingsSection("GitHub account login")
  Text(
      text =
          "Connect your GitHub account with a Personal Access Token (PAT) and your main GitHub link. " +
              "Your PAT is encrypted in Android Keystore (AES-256-GCM) and never shared with AI agents or workspace files.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(10.dp))

  if (isLoggedIn) {
    // Connected account summary card
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.green.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Box(
            modifier =
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .background(palette.green.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              imageVector = Icons.Outlined.Lock,
              contentDescription = "Encrypted GitHub login",
              tint = palette.green,
              modifier = Modifier.size(18.dp),
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = "@$displayLogin",
              style =
                  TextStyle(
                      fontFamily = PlusJakartaFamily,
                      fontWeight = FontWeight.Bold,
                      fontSize = 15.sp,
                  ),
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          Text(
              text = "$displayAccountUrl · PAT encrypted in Keystore",
              style = MonoPillStyle,
              color = palette.green,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SecondaryButton(
            label = "Refresh",
            icon = Icons.Outlined.Refresh,
            enabled = !busy,
            onClick = onRefreshCloudWorkspace,
            modifier = Modifier.weight(1f).testTag("cloud_refresh_button"),
        )
        SecondaryButton(
            label = "Logout",
            icon = Icons.AutoMirrored.Outlined.Logout,
            enabled = !busy,
            onClick = {
              patInput = ""
              onLogoutGitHub()
            },
            modifier = Modifier.weight(1f).testTag("cloud_logout_button"),
        )
      }
    }
  } else {
    // Login form
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      OutlinedTextField(
          value = mainUrlInput,
          onValueChange = { mainUrlInput = it },
          label = { Text("GitHub main link (e.g. https://github.com/username)", fontSize = 12.sp) },
          placeholder = { Text("github.com/username or github.com/username/repo", fontSize = 12.sp) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("cloud_github_url_input"),
      )

      if (mainUrlInput.isNotBlank()) {
        val previewColor = if (normalizedPreview != null) palette.green else palette.red
        val previewText =
            if (normalizedPreview != null) {
              if (normalizedPreview.strippedSubpath) {
                "Detected account: ${normalizedPreview.accountUrl} (repo path stripped automatically)"
              } else {
                "Detected account: ${normalizedPreview.accountUrl}"
              }
            } else {
              "Enter a valid github.com/<username> link"
            }
        Text(
            text = previewText,
            style = MonoPillStyle,
            color = previewColor,
            modifier = Modifier.testTag("cloud_github_url_preview"),
        )
      }

      OutlinedTextField(
          value = patInput,
          onValueChange = { patInput = it },
          label = { Text("GitHub Personal Access Token (PAT)", fontSize = 12.sp) },
          placeholder = { Text("ghp_... or github_pat_...", fontSize = 12.sp) },
          singleLine = true,
          visualTransformation = if (showPat) VisualTransformation.None else PasswordVisualTransformation(),
          trailingIcon = {
            IconButtonLike(onClick = { showPat = !showPat }) {
              Icon(
                  imageVector = if (showPat) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                  contentDescription = if (showPat) "Hide token" else "Show token",
                  tint = palette.muted,
                  modifier = Modifier.size(18.dp),
              )
            }
          },
          modifier = Modifier.fillMaxWidth().testTag("cloud_github_pat_input"),
      )

      PrimaryButton(
          label = if (busy) "Connecting…" else "Connect GitHub",
          enabled = !busy && patInput.isNotBlank() && normalizedPreview != null,
          onClick = { onConnectGitHub(patInput, mainUrlInput) },
          modifier = Modifier.fillMaxWidth().testTag("cloud_connect_button"),
      )

      Text(
          text =
              "Required PAT scopes: Classic (repo + workflow) · or Fine-Grained " +
                  "(Administration, Contents, Actions, Workflows — Read & Write).",
          style = MonoPillStyle,
          color = palette.faint,
      )
    }
  }

  // Busy or error banner
  if (busy && state.cloudActionMessage.isNotBlank()) {
    Spacer(Modifier.height(10.dp))
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.accentSoft)
                .border(1.dp, palette.accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      CircularProgressIndicator(
          modifier = Modifier.size(16.dp),
          strokeWidth = 2.dp,
          color = palette.accent,
      )
      Text(
          text = state.cloudActionMessage,
          style = MonoPillStyle,
          color = palette.text,
          modifier = Modifier.weight(1f),
      )
    }
  } else if (cloud.lastError.isNotBlank()) {
    Spacer(Modifier.height(10.dp))
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.red.copy(alpha = 0.12f))
                .border(1.dp, palette.red.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.ErrorOutline,
          contentDescription = null,
          tint = palette.red,
          modifier = Modifier.size(16.dp),
      )
      Text(
          text = cloud.lastError,
          style = MonoPillStyle,
          color = palette.red,
          modifier = Modifier.weight(1f),
      )
    }
  } else if (state.cloudActionMessage.isNotBlank()) {
    Spacer(Modifier.height(10.dp))
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.surface2)
                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.CheckCircle,
          contentDescription = null,
          tint = palette.green,
          modifier = Modifier.size(15.dp),
      )
      Text(
          text = state.cloudActionMessage,
          style = MonoPillStyle,
          color = palette.textDim,
          modifier = Modifier.weight(1f),
      )
    }
  }

  // ── 2. Cloud Workspace Engine ──
  SettingsSection("Cloud Workspace")
  Text(
      text =
          "Creates a hidden random GitHub workspace repo and a local-only scoped proxy on 127.0.0.1 " +
              "that converts your PAT into a local API key restricted to Contents & Actions only. " +
              "AI builds heavy apps in the cloud, downloads source + compiled binaries to your phone, and cleans the cloud repo contents.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(10.dp))

  // Visibility selector (Public vs Private)
  if (!cloud.workspaceCreated) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      VisibilityChip(
          title = "Public",
          subtitle = "Unlimited free CI · Secret Guard ON",
          selected = activeVisibility == "public",
          onClick = { onSetVisibility("public") },
          modifier = Modifier.weight(1f).testTag("cloud_visibility_public"),
      )
      VisibilityChip(
          title = "Private",
          subtitle = "Hidden repo · Free tier minutes",
          selected = activeVisibility == "private",
          onClick = { onSetVisibility("private") },
          modifier = Modifier.weight(1f).testTag("cloud_visibility_private"),
      )
    }
    Spacer(Modifier.height(10.dp))
    PrimaryButton(
        label = if (busy) "Preparing Cloud Workspace…" else "Create Cloud Workspace",
        enabled = isLoggedIn && !busy,
        onClick = onCreateCloudWorkspace,
        modifier = Modifier.fillMaxWidth().testTag("cloud_create_workspace_button"),
    )
  } else {
    // Active Cloud Workspace Status Card (raw repo name is intentionally NEVER displayed)
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.accent.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Box(
            modifier =
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .background(palette.accentSoftStrong),
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              imageVector = Icons.Outlined.CloudDone,
              contentDescription = "Cloud Workspace active",
              tint = palette.accent,
              modifier = Modifier.size(18.dp),
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = "Cloud Workspace Created",
              style =
                  TextStyle(
                      fontFamily = PlusJakartaFamily,
                      fontWeight = FontWeight.Bold,
                      fontSize = 15.sp,
                  ),
              color = palette.text,
          )
          Text(
              text = "Connected · Repo name hidden · ${cloud.visibility.uppercase()}",
              style = MonoPillStyle,
              color = palette.green,
          )
        }
      }

      Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))

      CloudDetailRow("Workspace ID", cloud.workspaceId.ifBlank { "CW-0000000" })
      CloudDetailRow(
          "Local Bridge",
          if (cloud.proxyRunning && cloud.proxyPort > 0) "127.0.0.1:${cloud.proxyPort} (loopback only)"
          else "Offline",
      )
      CloudDetailRow("Local Scoped Key", cloud.scopedKeyMasked.ifBlank { "ocx_cw_••••" })
      CloudDetailRow("Hardcoded Scope", cloud.permissions.joinToString(" · "))

      Row(
          modifier =
              Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(9.dp))
                  .background(palette.green.copy(alpha = 0.1f))
                  .padding(horizontal = 10.dp, vertical = 7.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
            imageVector = Icons.Outlined.Shield,
            contentDescription = null,
            tint = palette.green,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = "Secret Guard active — blocks .env, keystores, SSH keys & leaked PATs before upload.",
            style = MonoPillStyle,
            color = palette.textDim,
            modifier = Modifier.weight(1f),
        )
      }
    }

    Spacer(Modifier.height(10.dp))

    // Auto-clean toggle
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text = "Auto-clean cloud repo after pull",
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                ),
            color = palette.text,
        )
        Text(
            text = "Purges remote source, git history & workflow runs after downloading to local workspace. Keeps workspace connected.",
            style = MonoPillStyle,
            color = palette.muted,
        )
      }
      Spacer(Modifier.width(10.dp))
      Switch(
          checked = cfg.githubCloudAutoClean,
          onCheckedChange = onSetAutoClean,
          modifier = Modifier.testTag("cloud_autoclean_switch"),
      )
    }

    Spacer(Modifier.height(10.dp))

    // Direct workspace operations
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      SecondaryButton(
          label = "Push to Cloud",
          icon = Icons.Outlined.CloudUpload,
          enabled = !busy,
          onClick = onPushToCloud,
          modifier = Modifier.weight(1f).testTag("cloud_push_button"),
      )
      SecondaryButton(
          label = "Pull Build",
          icon = Icons.Outlined.CloudDownload,
          enabled = !busy,
          onClick = { onPullFromCloud(cfg.githubCloudAutoClean) },
          modifier = Modifier.weight(1f).testTag("cloud_pull_button"),
      )
    }
    Spacer(Modifier.height(8.dp))
    SecondaryButton(
        label = "Clean Cloud Repo Contents (Keep Connected)",
        icon = Icons.Outlined.CleaningServices,
        enabled = !busy,
        onClick = { onCleanCloudRepo(false) },
        modifier = Modifier.fillMaxWidth().testTag("cloud_clean_button"),
    )

    // Recent Cloud Builds
    SettingsSection("Recent cloud builds")
    if (cloud.recentRuns.isEmpty()) {
      Text(
          text = "No cloud builds yet. Ask OpenCode or BYOAK Harness to build your project using Cloud Workspace, or tap Push to Cloud above.",
          style = MonoPillStyle,
          color = palette.muted,
      )
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        cloud.recentRuns.forEach { run ->
          CloudRunRow(run = run)
        }
      }
    }
  }
}

@Composable
private fun VisibilityChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val palette = LocalOpencodePalette.current
  Column(
      modifier =
          modifier
              .clip(RoundedCornerShape(12.dp))
              .background(if (selected) palette.accentSoft else palette.surface)
              .border(
                  width = if (selected) 1.5.dp else 1.dp,
                  color = if (selected) palette.accent else palette.border,
                  shape = RoundedCornerShape(12.dp),
              )
              .clickable(onClick = onClick)
              .padding(11.dp),
      verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    Text(
        text = title,
        style =
            TextStyle(
                fontFamily = PlusJakartaFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
            ),
        color = if (selected) palette.accent else palette.text,
    )
    Text(
        text = subtitle,
        style = MonoPillStyle,
        color = palette.muted,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun CloudDetailRow(label: String, value: String) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
        text = label,
        style = MonoPillStyle,
        color = palette.muted,
    )
    Spacer(Modifier.width(10.dp))
    Text(
        text = value,
        style =
            TextStyle(
                fontFamily = JetBrainsMonoFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
            ),
        color = palette.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun CloudRunRow(run: CloudWorkflowRun) {
  val palette = LocalOpencodePalette.current
  val badgeColor =
      when {
        run.conclusion.equals("success", ignoreCase = true) -> palette.green
        run.conclusion.equals("failure", ignoreCase = true) -> palette.red
        run.status.equals("in_progress", ignoreCase = true) ||
            run.status.equals("queued", ignoreCase = true) -> palette.accent
        else -> palette.muted
      }
  val statusLabel =
      if (run.conclusion.isNotBlank()) run.conclusion.uppercase()
      else run.status.ifBlank { "UNKNOWN" }.uppercase()

  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(palette.surface)
              .border(1.dp, palette.border, RoundedCornerShape(11.dp))
              .padding(horizontal = 12.dp, vertical = 9.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Icon(
        imageVector = Icons.Outlined.CloudQueue,
        contentDescription = null,
        tint = badgeColor,
        modifier = Modifier.size(16.dp),
    )
    Column(modifier = Modifier.weight(1f)) {
      Text(
          text = run.name.ifBlank { "Workflow #${run.id}" },
          style =
              TextStyle(
                  fontFamily = PlusJakartaFamily,
                  fontWeight = FontWeight.SemiBold,
                  fontSize = 13.sp,
              ),
          color = palette.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Text(
          text = "run #${run.id} · ${run.event.ifBlank { "push" }}",
          style = MonoPillStyle,
          color = palette.muted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
    }
    Box(
        modifier =
            Modifier.clip(RoundedCornerShape(6.dp))
                .background(badgeColor.copy(alpha = 0.16f))
                .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
      Text(
          text = statusLabel,
          style =
              TextStyle(
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.Bold,
                  fontSize = 10.sp,
              ),
          color = badgeColor,
      )
    }
  }
}
