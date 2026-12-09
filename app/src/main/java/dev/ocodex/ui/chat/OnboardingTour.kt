package dev.ocodex.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocodex.R
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.theme.JetBrainsMonoFamily
import dev.ocodex.ui.theme.LocalOpencodePalette
import dev.ocodex.ui.theme.MonoPillStyle
import dev.ocodex.ui.theme.PlusJakartaFamily

/**
 * v4.2.0 one-time feature tour. Shown exactly once on first launch (and after a
 * full settings reset): it walks the user through setup, BYOAK keys, chat and
 * workspace tools — then a single [dev.ocodex.ui.ActiveOverlay] proceeds into a
 * clean chat. The completed flag is persisted in RuntimeConfigStore, so this
 * never nags again.
 */
private val TOUR_PAGE_COUNT = 5

@Composable
fun OnboardingTour(
    state: ChatUiState,
    onRunSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onComplete: () -> Unit,
) {
  val palette = LocalOpencodePalette.current
  var page by rememberSaveable { mutableStateOf(0) }

  Box(
      modifier =
          Modifier.fillMaxSize()
              .background(
                  Brush.verticalGradient(
                      listOf(
                          palette.bg,
                          palette.bg.copy(alpha = 0.96f),
                      ),
                  ),
              ),
  ) {
    Column(
        modifier =
            Modifier.fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
    ) {
      // Header row: step counter + skip
      Row(
          modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
            text = "STEP ${page + 1} / $TOUR_PAGE_COUNT",
            style =
                TextStyle(
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.sp,
                    letterSpacing = 1.6.sp,
                ),
            color = palette.muted,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = "Skip tour",
            style =
                TextStyle(
                    fontFamily = PlusJakartaFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                ),
            color = palette.muted,
            modifier =
                Modifier.clip(RoundedCornerShape(9.dp))
                    .clickable(onClick = onComplete)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
        )
      }

      // Page dots
      Row(
          modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        repeat(TOUR_PAGE_COUNT) { idx ->
          Box(
              modifier =
                  Modifier.size(width = if (idx == page) 22.dp else 7.dp, height = 7.dp)
                      .clip(RoundedCornerShape(4.dp))
                      .background(if (idx == page) palette.accent else palette.surface3),
          )
        }
      }

      // Page body
      Column(
          modifier =
              Modifier.weight(1f)
                  .fillMaxWidth()
                  .verticalScroll(rememberScrollState())
                  .padding(top = 26.dp, bottom = 8.dp),
      ) {
        when (page) {
          0 -> TourWelcomePage()
          1 -> TourSetupPage(state, palette, onRunSetup)
          2 -> TourKeysPage(onOpenSettings)
          3 -> TourChatAndToolsPage()
          else -> TourReadyPage()
        }
      }

      // Footer navigation
      Row(
          modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (page > 0) {
          Box(
              modifier =
                  Modifier.weight(0.55f)
                      .clip(RoundedCornerShape(11.dp))
                      .background(palette.surface2)
                      .border(1.dp, palette.border, RoundedCornerShape(11.dp))
                      .clickable { if (page > 0) page-- }
                      .padding(horizontal = 14.dp, vertical = 12.dp),
              contentAlignment = Alignment.Center,
          ) {
            Text(
                text = "Back",
                style = MaterialTheme.typography.labelLarge,
                color = palette.textDim,
            )
          }
        }
        val isLast = page == TOUR_PAGE_COUNT - 1
        Box(
            modifier =
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(palette.accent.copy(alpha = 0.88f), palette.accent),
                        ),
                    )
                    .clickable {
                      if (isLast) {
                        onComplete()
                      } else {
                        page++
                      }
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (isLast) "Proceed" else "Next",
                style = MaterialTheme.typography.labelLarge,
                color = Color(0xFF07110D),
                fontWeight = FontWeight.SemiBold,
            )
            if (!isLast) {
              Icon(
                  Icons.Outlined.ChevronRight,
                  contentDescription = null,
                  tint = Color(0xFF07110D),
                  modifier = Modifier.padding(start = 2.dp).size(15.dp),
              )
            }
          }
        }
      }
    }
  }
}

// ─────────────────────────────────────────────────────────────────────────────
// Pages
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun TourTitle(title: String, subtitle: String) {
  val palette = LocalOpencodePalette.current
  Text(
      text = title,
      style =
          TextStyle(
              fontFamily = PlusJakartaFamily,
              fontWeight = FontWeight.Bold,
              fontSize = 24.sp,
              lineHeight = 30.sp,
          ),
      color = palette.text,
  )
  Spacer(Modifier.height(8.dp))
  Text(
      text = subtitle,
      style =
          TextStyle(
              fontFamily = PlusJakartaFamily,
              fontWeight = FontWeight.Normal,
              fontSize = 14.sp,
              lineHeight = 20.sp,
          ),
      color = palette.textDim,
  )
}

@Composable
private fun TourBullet(text: String) {
  val palette = LocalOpencodePalette.current
  Row(
      modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
      verticalAlignment = Alignment.Top,
  ) {
    Box(
        modifier =
            Modifier.padding(top = 3.dp)
                .size(17.dp)
                .clip(CircleShape)
                .background(palette.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
      Icon(
          Icons.Filled.Check,
          contentDescription = null,
          tint = palette.accent,
          modifier = Modifier.size(11.dp),
      )
    }
    Text(
        text = text,
        style =
            TextStyle(
                fontFamily = PlusJakartaFamily,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
            ),
        color = palette.textDim,
        modifier = Modifier.padding(start = 10.dp),
    )
  }
}

@Composable
private fun TourSectionChip(text: String) {
  val palette = LocalOpencodePalette.current
  Text(
      text = text.uppercase(),
      style =
          TextStyle(
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = 10.sp,
              letterSpacing = 1.6.sp,
          ),
      color = palette.accent,
      modifier =
          Modifier.padding(bottom = 12.dp)
              .clip(RoundedCornerShape(7.dp))
              .background(palette.accentSoft)
              .padding(horizontal = 10.dp, vertical = 5.dp),
  )
}

@Composable
private fun TourWelcomePage() {
  val palette = LocalOpencodePalette.current
  Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
    Image(
        // v4.2.1 crash fix: `painterResource` cannot load `<adaptive-icon>` resources —
        // on API 26+ `R.mipmap.ic_launcher` resolves to an AdaptiveIconDrawable and
        // painterResource() throws IllegalStateException for anything that is not a
        // raster or vector drawable. This tour is the very first screen after a fresh
        // install, so that throw force-closed the app on launch. Render the plain
        // raster copy of the artwork instead; the launcher icons are untouched.
        painter = painterResource(R.drawable.ic_launcher_full),
        contentDescription = "OpencodeX",
        modifier =
            Modifier.size(104.dp)
                .clip(RoundedCornerShape(24.dp))
                .border(1.dp, palette.borderStrong, RoundedCornerShape(24.dp)),
    )
    Spacer(Modifier.height(18.dp))
    Text(
        text = "Meet OpencodeX",
        style =
            TextStyle(
                fontFamily = PlusJakartaFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
            ),
        color = palette.text,
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text =
            "The full OpenCode coding agent — the same engine as the terminal and web UI — " +
                "running natively on your phone. No accounts, no subscription, no telemetry.",
        style =
            TextStyle(
                fontFamily = PlusJakartaFamily,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        color = palette.textDim,
        modifier = Modifier.padding(bottom = 16.dp),
    )
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(14.dp),
    ) {
      TourBullet("Real native engine: Go bridge + Bionic OpenCode, 100% on-device")
      TourBullet("Your keys, your providers — bring any AI API you like")
      TourBullet("Files, Git, streaming replies and slash commands, like the desktop TUI")
    }
  }
}

@Composable
private fun TourSetupPage(
    state: ChatUiState,
    palette: dev.ocodex.ui.theme.OpencodePalette,
    onRunSetup: () -> Unit,
) {
  val setup = state.setup
  Column(modifier = Modifier.fillMaxWidth()) {
    TourSectionChip("One-time setup")
    TourTitle(
        title = "Download the engine once",
        subtitle =
            "The first setup downloads the Termux bootstrap (~32 MB) and native Bionic " +
                "OpenCode v2.4.6 (~68 MB), then relocates everything into OpencodeX's private space. " +
                "It runs once — every later launch boots instantly.",
    )
    Spacer(Modifier.height(16.dp))
    if (setup.isRunning) {
      LinearProgressRow(setup.overallProgress, palette)
      Spacer(Modifier.height(10.dp))
      Text(
          text = setup.statusHeadline,
          style = MonoPillStyle,
          color = palette.muted,
      )
    } else if (setup.isCompleted) {
      TourBullet("Engine installed on this device")
      TourBullet("Launches automatically whenever you open OpencodeX")
    } else {
      Text(
          text = setup.statusHeadline,
          style =
              TextStyle(
                  fontFamily = PlusJakartaFamily,
                  fontSize = 13.5.sp,
                  lineHeight = 19.sp,
              ),
          color = palette.textDim,
      )
    }
    Spacer(Modifier.height(16.dp))
    TourAccentButton(
        label =
            when {
              setup.isRunning -> "Working…"
              setup.isCompleted -> "Run setup again"
              else -> "Set up & download all"
            },
        enabled = !setup.isRunning && !setup.needsBundledApk,
        onClick = onRunSetup,
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text =
            "Prefer to look around first? Skip it — the chat screen shows a setup reminder " +
                "until the engine is installed, and you can start it anytime from Settings.",
        style = MonoPillStyle,
        color = palette.faint,
    )
  }
}

@Composable
private fun TourKeysPage(onOpenSettings: () -> Unit) {
  val palette = LocalOpencodePalette.current
  Column(modifier = Modifier.fillMaxWidth()) {
    TourSectionChip("Bring your own AI")
    TourTitle(
        title = "Any AI provider you want",
        subtitle =
            "Out of the box the engine works with free models. Paste an API key for " +
                "Anthropic, OpenAI, Gemini, OpenRouter, Groq, DeepSeek, xAI, Mistral or " +
                "Together — or add any OpenAI-compatible endpoint (Ollama, LM Studio, " +
                "internal gateways) as a custom provider.",
    )
    Spacer(Modifier.height(16.dp))
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(14.dp),
    ) {
      TourBullet("Settings → AI providers (BYOAK) → pick a provider, paste the key")
      TourBullet("Custom provider: ID + base URL + API key + model IDs")
      TourBullet("Keys live only on this device — injected into the engine at startup")
      TourBullet("The engine restarts itself when needed so new keys apply immediately")
    }
    Spacer(Modifier.height(16.dp))
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(11.dp))
                .background(palette.surface2)
                .border(1.dp, palette.accentSoftStrong, RoundedCornerShape(11.dp))
                .clickable(onClick = onOpenSettings)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
      Text(
          text = "Open Settings & add a key now",
          style = MaterialTheme.typography.labelLarge,
          color = palette.accent,
          fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

@Composable
private fun TourChatAndToolsPage() {
  val palette = LocalOpencodePalette.current
  Column(modifier = Modifier.fillMaxWidth()) {
    TourSectionChip("Chat & workspace")
    TourTitle(
        title = "Everything the TUI can do",
        subtitle = "A quick map of what lives where once you're in the chat:",
    )
    Spacer(Modifier.height(14.dp))
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(14.dp),
    ) {
      TourBullet("Replies stream live — reasoning, tools and text, token by token")
      TourBullet("Type / for slash commands, toggle Build/Plan under the composer")
      TourBullet("Attach any file — it lands in your workspace for the agent to use")
      TourBullet("Folder icon: browse & edit workspace files; branch icon: Git status, log, diff, commit & clone")
      TourBullet("Menu drawer: conversations, search, compact, fork, export, workspaces")
      TourBullet("Model pill at the top: pick any model from your connected providers")
    }
  }
}

@Composable
private fun TourReadyPage() {
  val palette = LocalOpencodePalette.current
  Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier.fillMaxWidth(),
  ) {
    Spacer(Modifier.height(22.dp))
    Box(
        modifier =
            Modifier.size(84.dp)
                .clip(CircleShape)
                .background(palette.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
      Icon(
          Icons.Filled.Check,
          contentDescription = null,
          tint = palette.accent,
          modifier = Modifier.size(40.dp),
      )
    }
    Spacer(Modifier.height(20.dp))
    Text(
        text = "You're all set",
        style =
            TextStyle(
                fontFamily = PlusJakartaFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
            ),
        color = palette.text,
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text =
            "This tour shows only once. From here you land straight in a clean chat — " +
                "the engine boots itself in the background. Everything can be revisited " +
                "from Settings at any time.",
        style =
            TextStyle(
                fontFamily = PlusJakartaFamily,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        color = palette.textDim,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
  }
}

@Composable
private fun TourAccentButton(label: String, enabled: Boolean, onClick: () -> Unit) {
  val palette = LocalOpencodePalette.current
  Box(
      modifier =
          Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(11.dp))
              .background(
                  if (enabled) {
                    Brush.horizontalGradient(listOf(palette.accent.copy(alpha = 0.85f), palette.accent))
                  } else {
                    Brush.horizontalGradient(listOf(palette.surface3, palette.surface3))
                  },
              )
              .clickable(enabled = enabled, onClick = onClick)
              .padding(horizontal = 14.dp, vertical = 12.dp),
      contentAlignment = Alignment.Center,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
          Icons.Outlined.Download,
          contentDescription = null,
          tint = if (enabled) Color(0xFF07110D) else palette.faint,
          modifier = Modifier.size(15.dp),
      )
      Text(
          text = label,
          style = MaterialTheme.typography.labelLarge,
          color = if (enabled) Color(0xFF07110D) else palette.faint,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(start = 7.dp),
      )
    }
  }
}
