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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.engine.CloudWorkflowRun
import dev.ocodex.engine.CloudWorkspaceParser
import dev.ocodex.engine.CloudWorkspaceStatus
import dev.ocodex.engine.GitHubRateLimitInfo
import dev.ocodex.engine.GitHubRepoInfo
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.chat.IconButtonLike
import dev.ocodex.ui.chat.PrimaryButton
import dev.ocodex.ui.chat.SecondaryButton
import dev.ocodex.ui.chat.SettingsSection
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Dedicated GitHub Workspace Automation settings window (right below BYOAK Harness):
 * 1. 1-Tap Workspace Mode Switch (Local Workspace [Green] <-> GitHub Workspace [Green])
 * 2. Encrypted GitHub account login (AES-256-GCM PAT + auto-normalized main GitHub link)
 * 3. Live GitHub API Rate Limit meter (Used / Max, Remaining, progress bar & reset timer)
 * 4. Repository dropdown menu + strict single-repo Lock / Unlock (blocks all other repos)
 * 5. Server-enforced 15-20s Push Cooldown + Push & Pull Build actions + recent CI runs
 *
 * No repo purging or destructive DELETE/force-push actions exist anywhere in this flow.
 */
@Composable
fun GitHubCloudSettingsPane(
    state: ChatUiState,
    onConnectGitHub: (pat: String, mainUrl: String) -> Unit,
    onRefreshGitHubRepos: () -> Unit,
    onLockGitHubRepo: (repoFullName: String, defaultBranch: String) -> Unit,
    onUnlockGitHubRepo: () -> Unit,
    onToggleWorkspaceMode: () -> Unit,
    onSetPushCooldownSeconds: (Int) -> Unit,
    onRefreshCloudWorkspace: () -> Unit,
    onPushToCloud: () -> Unit,
    onPullFromCloud: () -> Unit,
    onLogoutGitHub: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val cfg = state.providerConfig
  val cloud = state.cloudWorkspace
  val busy = state.cloudBusy

  var patInput by rememberSaveable { mutableStateOf("") }
  var mainUrlInput by rememberSaveable { mutableStateOf(cfg.githubMainUrl) }
  var showPat by rememberSaveable { mutableStateOf(false) }
  var repoMenuExpanded by remember { mutableStateOf(false) }
  var selectedRepoFullName by rememberSaveable { mutableStateOf(cfg.githubLockedRepo) }

  LaunchedEffect(cfg.githubMainUrl) {
    if (mainUrlInput.isBlank() && cfg.githubMainUrl.isNotBlank()) {
      mainUrlInput = cfg.githubMainUrl
    }
  }

  LaunchedEffect(cloud.availableRepos, cloud.lockedRepoFullName) {
    if (cloud.lockedRepoFullName.isNotBlank()) {
      selectedRepoFullName = cloud.lockedRepoFullName
    } else if (selectedRepoFullName.isBlank() ||
        cloud.availableRepos.none { it.fullName.equals(selectedRepoFullName, ignoreCase = true) }) {
      selectedRepoFullName = cloud.availableRepos.firstOrNull()?.fullName.orEmpty()
    }
  }

  // Live 1-second clock tick for both push cooldown countdown and GitHub API rate-limit reset timer
  var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(cloud.nextPushAllowedAtMs, cloud.rateLimit.resetAtUnix, cloud.connected) {
    while (true) {
      nowMs = System.currentTimeMillis()
      val needsCooldownTick = cloud.nextPushAllowedAtMs > nowMs
      val needsResetTick = cloud.connected && cloud.rateLimit.resetAtUnix * 1000L > nowMs
      if (!needsCooldownTick && !needsResetTick) break
      delay(500L)
    }
  }

  val liveCooldownSec =
      remember(nowMs, cloud.nextPushAllowedAtMs, cloud.cooldownRemainingSec) {
        if (cloud.nextPushAllowedAtMs > 0L) {
          val remMs = cloud.nextPushAllowedAtMs - nowMs
          if (remMs > 0L) ((remMs + 999L) / 1000L).toInt() else 0
        } else {
          cloud.cooldownRemainingSec.coerceAtLeast(0)
        }
      }

  val normalizedPreview = remember(mainUrlInput) { CloudWorkspaceParser.normalizeGitHubOwnerUrl(mainUrlInput) }
  val isLoggedIn = cloud.connected || (cfg.githubPat.isNotBlank() && cfg.githubLogin.isNotBlank())
  val displayLogin = cloud.githubLogin.ifBlank { cfg.githubLogin }
  val displayAccountUrl = cloud.accountUrl.ifBlank { cfg.githubMainUrl }
  val githubModeGreen = cloud.isGitHubModeActive
  val activeCooldown =
      if (cloud.pushCooldownSeconds in CloudWorkspaceStatus.MIN_PUSH_COOLDOWN_SECONDS..CloudWorkspaceStatus.MAX_PUSH_COOLDOWN_SECONDS) {
        cloud.pushCooldownSeconds
      } else {
        cfg.githubPushCooldownSeconds
      }
  val selectedRepoInfo: GitHubRepoInfo? =
      cloud.availableRepos.firstOrNull { it.fullName.equals(selectedRepoFullName, ignoreCase = true) }
          ?: cloud.availableRepos.firstOrNull()

  // ── 1. Workspace Mode Switch (1-Tap Local Green <-> GitHub Green) ──
  SettingsSection("Workspace mode")
  WorkspaceModeToggleCard(
      isGitHubGreen = githubModeGreen,
      repoLocked = cloud.repoLocked,
      lockedRepoFullName = cloud.lockedRepoFullName,
      busy = busy,
      onToggle = onToggleWorkspaceMode,
  )

  Spacer(Modifier.height(6.dp))

  // ── 2. GitHub Account Login (Encrypted) ──
  SettingsSection("GitHub account login")
  Text(
      text =
          "Connect your GitHub account with a Personal Access Token (PAT) and your main GitHub link. " +
              "Your PAT is encrypted in Android Keystore (AES-256-GCM) and never exposed to AI agents or workspace files.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(10.dp))

  if (isLoggedIn) {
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
              selectedRepoFullName = ""
              onLogoutGitHub()
            },
            modifier = Modifier.weight(1f).testTag("cloud_logout_button"),
        )
      }
    }
  } else {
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
              "Required PAT permissions (3 scopes): Fine-Grained — Contents, Actions, Workflows (Read & Write) · " +
                  "or Classic PAT — repo + workflow.",
          style = MonoPillStyle,
          color = palette.faint,
      )
    }
  }

  // Busy, error, or action message banner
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

  // ── 3. Live GitHub API Rate Limit Meter ──
  if (isLoggedIn) {
    SettingsSection("GitHub API rate limit")
    GitHubRateLimitCard(
        rateLimit = cloud.rateLimit,
        nowMs = nowMs,
        busy = busy,
        onRefresh = onRefreshCloudWorkspace,
    )
  }

  // ── 4. Repository Dropdown & Strict Single-Repo Lock ──
  SettingsSection("Repository lock")
  Text(
      text =
          "Pick one repository from your GitHub account and lock it. " +
              "When GitHub Workspace is green, AI agents are strictly locked to this repository, " +
              "cannot access any other repo, and must compile via GitHub Actions instead of local device builds.",
      style = MonoPillStyle,
      color = palette.muted,
  )
  Spacer(Modifier.height(10.dp))

  if (!isLoggedIn) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(14.dp),
    ) {
      Text(
          text = "Connect your GitHub account above to load your repositories and lock a workspace repo.",
          style = MonoPillStyle,
          color = palette.muted,
      )
    }
  } else if (!cloud.repoLocked) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
            text = "Choose repository (${cloud.availableRepos.size})",
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp,
                ),
            color = palette.text,
        )
        Row(
            modifier =
                Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !busy, onClick = onRefreshGitHubRepos)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("github_reload_repos_button"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Icon(
              imageVector = Icons.Outlined.Refresh,
              contentDescription = "Reload repositories",
              tint = palette.accent,
              modifier = Modifier.size(14.dp),
          )
          Text(
              text = "Reload",
              style = MonoPillStyle,
              color = palette.accent,
          )
        }
      }

      // Dropdown selector
      Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(palette.surface2)
                    .border(1.dp, palette.border, RoundedCornerShape(11.dp))
                    .clickable(enabled = !busy && cloud.availableRepos.isNotEmpty()) {
                      repoMenuExpanded = true
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("github_repo_dropdown"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Column(modifier = Modifier.weight(1f)) {
            if (selectedRepoInfo != null) {
              Text(
                  text = selectedRepoInfo.fullName,
                  style =
                      TextStyle(
                          fontFamily = JetBrainsMonoFamily,
                          fontWeight = FontWeight.SemiBold,
                          fontSize = 12.5.sp,
                      ),
                  color = palette.text,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
              Text(
                  text =
                      "${if (selectedRepoInfo.isPrivate) "PRIVATE" else "PUBLIC"} · branch: ${selectedRepoInfo.defaultBranch}",
                  style = MonoPillStyle,
                  color = palette.muted,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
              )
            } else {
              Text(
                  text = if (busy) "Loading repositories…" else "No repositories loaded — tap Reload",
                  style = MonoPillStyle,
                  color = palette.muted,
              )
            }
          }
          Icon(
              imageVector = Icons.Outlined.ArrowDropDown,
              contentDescription = "Select repository",
              tint = palette.textDim,
              modifier = Modifier.size(22.dp),
          )
        }

        DropdownMenu(
            expanded = repoMenuExpanded,
            onDismissRequest = { repoMenuExpanded = false },
            modifier = Modifier.background(palette.surface),
        ) {
          cloud.availableRepos.forEach { repo ->
            val isChosen = repo.fullName.equals(selectedRepoFullName, ignoreCase = true)
            DropdownMenuItem(
                text = {
                  Column {
                    Text(
                        text = repo.fullName,
                        style =
                            TextStyle(
                                fontFamily = JetBrainsMonoFamily,
                                fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 12.sp,
                            ),
                        color = if (isChosen) palette.green else palette.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${if (repo.isPrivate) "Private" else "Public"} · ${repo.defaultBranch}",
                        style = MonoPillStyle,
                        color = palette.muted,
                    )
                  }
                },
                onClick = {
                  selectedRepoFullName = repo.fullName
                  repoMenuExpanded = false
                },
                modifier = Modifier.testTag("github_repo_option_${repo.name}"),
            )
          }
        }
      }

      PrimaryButton(
          label =
              if (busy) "Locking repository…"
              else if (selectedRepoInfo != null) "Lock ${selectedRepoInfo.name} & Activate GitHub Workspace"
              else "Lock Selected Repository",
          enabled = !busy && selectedRepoInfo != null,
          onClick = {
            selectedRepoInfo?.let { repo ->
              onLockGitHubRepo(repo.fullName, repo.defaultBranch)
            }
          },
          modifier = Modifier.fillMaxWidth().testTag("github_lock_repo_button"),
      )
    }
  } else {
    // Locked Repository Card
    val cardBorderColor = if (githubModeGreen) palette.green.copy(alpha = 0.65f) else palette.accent.copy(alpha = 0.5f)
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.2.dp, cardBorderColor, RoundedCornerShape(14.dp))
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
                    .background(
                        if (githubModeGreen) palette.green.copy(alpha = 0.16f)
                        else palette.accentSoftStrong,
                    ),
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              imageVector = Icons.Outlined.Lock,
              contentDescription = "Repository locked",
              tint = if (githubModeGreen) palette.green else palette.accent,
              modifier = Modifier.size(18.dp),
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = cloud.lockedRepoFullName,
              style =
                  TextStyle(
                      fontFamily = JetBrainsMonoFamily,
                      fontWeight = FontWeight.Bold,
                      fontSize = 13.5.sp,
                  ),
              color = palette.text,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          Text(
              text =
                  "LOCKED · ${if (cloud.lockedRepoPrivate) "PRIVATE" else "PUBLIC"} · branch: ${cloud.lockedRepoBranch}",
              style = MonoPillStyle,
              color = if (githubModeGreen) palette.green else palette.accent,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))

      CloudDetailRow(
          "Local Build Guard",
          if (cloud.localBuildBlocked) "ACTIVE (Local compile blocked)" else "PAUSED (Local mode)",
      )
      CloudDetailRow(
          "Local Bridge",
          if (cloud.proxyRunning && cloud.proxyPort > 0) "127.0.0.1:${cloud.proxyPort} (loopback only)"
          else "Offline",
      )
      CloudDetailRow("Local Scoped Key", cloud.scopedKeyMasked.ifBlank { "ocx_gh_••••" })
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
            text =
                "Single-repo lock + Secret Guard ON. DELETE, repo purging & force-push are permanently disabled.",
            style = MonoPillStyle,
            color = palette.textDim,
            modifier = Modifier.weight(1f),
        )
      }

      SecondaryButton(
          label = "Unlock Repository (Switch Repo)",
          icon = Icons.Outlined.LockOpen,
          enabled = !busy,
          onClick = onUnlockGitHubRepo,
          modifier = Modifier.fillMaxWidth().testTag("github_unlock_repo_button"),
      )
    }

    // ── 5. Push Cooldown (15-20s) & GitHub Actions Controls ──
    SettingsSection("Push cooldown & Actions")
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
            imageVector = Icons.Outlined.Timer,
            contentDescription = null,
            tint = if (liveCooldownSec > 0) palette.amber else palette.green,
            modifier = Modifier.size(16.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = "Minimum gap between pushes (${activeCooldown}s)",
              style =
                  TextStyle(
                      fontFamily = PlusJakartaFamily,
                      fontWeight = FontWeight.SemiBold,
                      fontSize = 13.sp,
                  ),
              color = palette.text,
          )
          Text(
              text =
                  if (liveCooldownSec > 0)
                    "Cooldown active — next push allowed in ${liveCooldownSec}s (enforced on Go bridge)."
                  else
                    "Ready to push · protects your GitHub API rate limit & prevents rapid duplicate CI runs.",
              style = MonoPillStyle,
              color = if (liveCooldownSec > 0) palette.amber else palette.muted,
          )
        }
      }

      Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        listOf(15, 18, 20).forEach { sec ->
          val selected = activeCooldown == sec
          Box(
              modifier =
                  Modifier.weight(1f)
                      .heightIn(min = 42.dp)
                      .clip(RoundedCornerShape(9.dp))
                      .background(if (selected) palette.green.copy(alpha = 0.16f) else palette.surface2)
                      .border(
                          width = if (selected) 1.5.dp else 1.dp,
                          color = if (selected) palette.green else palette.border,
                          shape = RoundedCornerShape(9.dp),
                      )
                      .clickable(enabled = !busy) { onSetPushCooldownSeconds(sec) }
                      .testTag("github_cooldown_$sec"),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = "${sec}s",
                style =
                    TextStyle(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 12.sp,
                    ),
                color = if (selected) palette.green else palette.textDim,
            )
          }
        }
      }

      Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SecondaryButton(
            label = if (liveCooldownSec > 0) "Cooldown · ${liveCooldownSec}s" else "Push to GitHub",
            icon = Icons.Outlined.CloudUpload,
            enabled = !busy && liveCooldownSec == 0,
            onClick = onPushToCloud,
            modifier = Modifier.weight(1f).testTag("cloud_push_button"),
        )
        SecondaryButton(
            label = "Pull Build",
            icon = Icons.Outlined.CloudDownload,
            enabled = !busy,
            onClick = onPullFromCloud,
            modifier = Modifier.weight(1f).testTag("cloud_pull_button"),
        )
      }
    }

    // Recent GitHub Actions Builds
    SettingsSection("Recent GitHub Actions runs")
    if (cloud.recentRuns.isEmpty()) {
      Text(
          text =
              "No workflow runs yet. With GitHub Workspace green, ask OpenCode or BYOAK Harness to build your app via GitHub Actions, or tap Push to GitHub above.",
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

/**
 * 1-Tap Workspace Mode Switch:
 * Tap 1 -> Local Workspace (Green)
 * Tap 2 -> GitHub Workspace (Green)
 * Tap 3 -> Local Workspace (Green)
 */
@Composable
private fun WorkspaceModeToggleCard(
    isGitHubGreen: Boolean,
    repoLocked: Boolean,
    lockedRepoFullName: String,
    busy: Boolean,
    onToggle: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val localBg by
      animateColorAsState(
          targetValue = if (!isGitHubGreen) palette.green.copy(alpha = 0.18f) else Color.Transparent,
          label = "localModeBg",
      )
  val githubBg by
      animateColorAsState(
          targetValue = if (isGitHubGreen) palette.green.copy(alpha = 0.18f) else Color.Transparent,
          label = "githubModeBg",
      )

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(14.dp))
              .background(palette.surface)
              .border(1.dp, palette.green.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
              .padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    // 1-Tap Switch Track (tapping anywhere switches Local Green <-> GitHub Green)
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surface2)
                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                .clickable(enabled = !busy, role = Role.Switch, onClick = onToggle)
                .padding(4.dp)
                .testTag("github_workspace_mode_toggle"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      // Left Half: Local Workspace
      Row(
          modifier =
              Modifier.weight(1f)
                  .heightIn(min = 44.dp)
                  .clip(RoundedCornerShape(9.dp))
                  .background(localBg)
                  .border(
                      width = if (!isGitHubGreen) 1.5.dp else 0.dp,
                      color = if (!isGitHubGreen) palette.green else Color.Transparent,
                      shape = RoundedCornerShape(9.dp),
                  )
                  .padding(horizontal = 8.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.Center,
      ) {
        Box(
            modifier =
                Modifier.size(8.dp)
                    .background(if (!isGitHubGreen) palette.green else palette.faint, CircleShape),
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Outlined.PhoneAndroid,
            contentDescription = null,
            tint = if (!isGitHubGreen) palette.green else palette.muted,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = "Local Workspace",
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = if (!isGitHubGreen) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 12.sp,
                ),
            color = if (!isGitHubGreen) palette.green else palette.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
      }

      // Right Half: GitHub Workspace
      Row(
          modifier =
              Modifier.weight(1f)
                  .heightIn(min = 44.dp)
                  .clip(RoundedCornerShape(9.dp))
                  .background(githubBg)
                  .border(
                      width = if (isGitHubGreen) 1.5.dp else 0.dp,
                      color = if (isGitHubGreen) palette.green else Color.Transparent,
                      shape = RoundedCornerShape(9.dp),
                  )
                  .padding(horizontal = 8.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.Center,
      ) {
        Box(
            modifier =
                Modifier.size(8.dp)
                    .background(if (isGitHubGreen) palette.green else palette.faint, CircleShape),
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = if (isGitHubGreen) Icons.Outlined.CloudDone else Icons.Outlined.CloudQueue,
            contentDescription = null,
            tint = if (isGitHubGreen) palette.green else palette.muted,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = "GitHub Workspace",
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = if (isGitHubGreen) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 12.sp,
                ),
            color = if (isGitHubGreen) palette.green else palette.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }

    val statusText =
        when {
          isGitHubGreen ->
              "GitHub Workspace is GREEN — local app creation & compilation are BLOCKED. " +
                  "AI must build using GitHub Actions on $lockedRepoFullName. Tap switch to return to Local."
          repoLocked ->
              "Local Workspace is GREEN — local builds run normally on this phone. " +
                  "$lockedRepoFullName stays locked & ready; tap switch once to jump back to GitHub Workspace."
          else ->
              "Local Workspace is GREEN — local builds run normally. " +
                  "Connect GitHub & lock a repo below to enable 1-tap switching to GitHub Workspace."
        }
    Text(
        text = statusText,
        style = MonoPillStyle,
        color = palette.textDim,
        modifier = Modifier.testTag("github_workspace_mode_status"),
    )
  }
}

@Composable
private fun GitHubRateLimitCard(
    rateLimit: GitHubRateLimitInfo,
    nowMs: Long,
    busy: Boolean,
    onRefresh: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  val numFmt = remember { NumberFormat.getIntegerInstance(Locale.US) }
  val maxLimit = rateLimit.limit
  val used = rateLimit.used
  val remaining = if (maxLimit > 0) rateLimit.remaining.coerceIn(0, maxLimit) else 0
  val ratio = if (maxLimit > 0) (used.toFloat() / maxLimit.toFloat()).coerceIn(0f, 1f) else 0f
  val barColor =
      when {
        maxLimit <= 0 -> palette.muted
        ratio >= 0.90f -> palette.red
        ratio >= 0.70f -> palette.amber
        else -> palette.green
      }

  val resetLabel =
      remember(rateLimit.resetAtUnix, nowMs) {
        if (rateLimit.resetAtUnix <= 0L) {
          "Syncing…"
        } else {
          val diffSec = ((rateLimit.resetAtUnix * 1000L - nowMs) / 1000L).coerceAtLeast(0L)
          if (diffSec == 0L) {
            "Resetting now"
          } else {
            val mins = diffSec / 60L
            val secs = diffSec % 60L
            "Resets in ${mins}m ${secs}s"
          }
        }
      }

  Column(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(14.dp))
              .background(palette.surface)
              .border(1.dp, palette.border, RoundedCornerShape(14.dp))
              .padding(14.dp)
              .testTag("github_rate_limit_card"),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
          imageVector = Icons.Outlined.Speed,
          contentDescription = null,
          tint = barColor,
          modifier = Modifier.size(17.dp),
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
            text =
                if (maxLimit > 0) "${numFmt.format(used)} / ${numFmt.format(maxLimit)} requests used"
                else "Rate limit not fetched yet",
            style =
                TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.5.sp,
                ),
            color = palette.text,
            modifier = Modifier.testTag("github_rate_limit_usage_text"),
        )
        Text(
            text =
                if (maxLimit > 0) "${numFmt.format(remaining)} remaining · $resetLabel"
                else "Tap refresh to inspect GitHub API quota",
            style = MonoPillStyle,
            color = barColor,
        )
      }
      IconButtonLike(
          onClick = { if (!busy) onRefresh() },
          modifier = Modifier.testTag("github_rate_limit_refresh"),
      ) {
        Icon(
            imageVector = Icons.Outlined.Refresh,
            contentDescription = "Refresh API rate limit",
            tint = palette.textDim,
            modifier = Modifier.size(16.dp),
        )
      }
    }

    LinearProgressIndicator(
        progress = { ratio },
        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
        color = barColor,
        trackColor = palette.surface2,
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
