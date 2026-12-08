package com.example.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.BuildConfig
import com.example.R
import com.example.engine.EngineState
import com.example.ui.OpencodeXUiState
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun WorkbenchScreen(
    uiState: OpencodeXUiState,
    onStartEngine: () -> Unit,
    onStopEngine: () -> Unit,
    onReload: () -> Unit,
    onConnectRemote: (String) -> Unit,
    onOpenEngineDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val engineState = uiState.engine.state
  val activeUrl =
      when {
        engineState is EngineState.Running -> engineState.url
        uiState.providerConfig.remoteServerUrl.startsWith("http://") ||
            uiState.providerConfig.remoteServerUrl.startsWith("https://") ->
            uiState.providerConfig.remoteServerUrl
        else -> null
      }

  if (activeUrl != null) {
    EmbeddedOpenCodeWebView(
        url = activeUrl,
        isLocal = engineState is EngineState.Running,
        reloadToken = uiState.webViewReloadToken,
        onReload = onReload,
        onStop = {
          if (engineState is EngineState.Running) onStopEngine() else onConnectRemote("")
        },
        modifier = modifier,
    )
  } else {
    EngineLaunchpad(
        uiState = uiState,
        onStartEngine = onStartEngine,
        onConnectRemote = onConnectRemote,
        onOpenEngineDiagnostics = onOpenEngineDiagnostics,
        modifier = modifier,
    )
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun EmbeddedOpenCodeWebView(
    url: String,
    isLocal: Boolean,
    reloadToken: Int,
    onReload: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var canGoBack by remember { mutableStateOf(false) }
  var pageError by remember { mutableStateOf<String?>(null) }

  BackHandler(enabled = canGoBack) { webViewRef?.goBack() }

  LaunchedEffect(reloadToken) {
    if (reloadToken > 0) {
      pageError = null
      webViewRef?.reload()
    }
  }

  Column(modifier = modifier.fillMaxSize()) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(
            modifier =
                Modifier.size(10.dp)
                    .clip(CircleShape)
                    .background(
                        if (isLocal) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.secondary
                    )
        )
        Column(modifier = Modifier.weight(1f)) {
          Text(
              text = if (isLocal) "Local OpenCode Engine" else "Remote OpenCode Server",
              style = MaterialTheme.typography.labelLarge,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
          Text(
              text = url,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              fontFamily = JetBrainsMonoFontFamily,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        IconButton(
            onClick = { webViewRef?.goBack() },
            enabled = canGoBack,
            modifier = Modifier.testTag("webview_back_button"),
        ) {
          Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = stringResource(R.string.cd_webview_back),
          )
        }
        IconButton(
            onClick = onReload,
            modifier = Modifier.testTag("webview_reload_button"),
        ) {
          Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = stringResource(R.string.cd_reload_webview),
          )
        }
        IconButton(
            onClick = onStop,
            modifier = Modifier.testTag("stop_engine_button"),
        ) {
          Icon(
              imageVector = Icons.Default.Stop,
              contentDescription = stringResource(R.string.action_stop_engine),
              tint = MaterialTheme.colorScheme.error,
          )
        }
      }
    }

    if (pageError != null) {
      Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
              text = pageError.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
          )
          OutlinedButton(onClick = onReload) { Text(stringResource(R.string.action_reload)) }
        }
      }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
          WebView(ctx).apply {
            settings.apply {
              javaScriptEnabled = true
              domStorageEnabled = true
              databaseEnabled = true
              allowFileAccess = false
              mediaPlaybackRequiresUserGesture = false
              mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
              cacheMode = WebSettings.LOAD_DEFAULT
              useWideViewPort = true
              loadWithOverviewMode = true
              builtInZoomControls = false
            }
            webChromeClient = WebChromeClient()
            webViewClient =
                object : WebViewClient() {
                  override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                    canGoBack = view?.canGoBack() == true
                    pageError = null
                  }

                  override fun onReceivedError(
                      view: WebView?,
                      request: WebResourceRequest?,
                      error: WebResourceError?,
                  ) {
                    if (request?.isForMainFrame == true) {
                      pageError = "Connection error: ${error?.description ?: "Unable to load $url"}"
                    }
                  }
                }
            loadUrl(url)
            webViewRef = this
          }
        },
        update = { wv ->
          webViewRef = wv
          if (wv.url == null) {
            wv.loadUrl(url)
          }
        },
    )
  }
}

@Composable
private fun EngineLaunchpad(
    uiState: OpencodeXUiState,
    onStartEngine: () -> Unit,
    onConnectRemote: (String) -> Unit,
    onOpenEngineDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val diag = uiState.engine.diagnostics
  val state = uiState.engine.state
  var remoteInput by rememberSaveable { mutableStateOf(uiState.providerConfig.remoteServerUrl) }

  val statusColor by
      animateColorAsState(
          targetValue =
              when (state) {
                is EngineState.Running -> MaterialTheme.colorScheme.primary
                is EngineState.Starting -> MaterialTheme.colorScheme.secondary
                is EngineState.Error -> MaterialTheme.colorScheme.error
                EngineState.Stopped -> MaterialTheme.colorScheme.tertiary
              },
          label = "engine_status_color",
      )

  val heroGradient =
      Brush.linearGradient(
          colors =
              listOf(
                  MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                  MaterialTheme.colorScheme.surface,
                  MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
              )
      )

  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
        modifier =
            Modifier.widthIn(max = 640.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      // Hero Banner Card
      Card(
          shape = RoundedCornerShape(24.dp),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
            modifier = Modifier.fillMaxWidth().background(heroGradient).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
            ) {
              Icon(
                  imageVector = Icons.Default.Terminal,
                  contentDescription = stringResource(R.string.cd_app_logo),
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.padding(10.dp).size(24.dp),
              )
            }
            Column(modifier = Modifier.weight(1f)) {
              Text(
                  text = "OpencodeX",
                  style = MaterialTheme.typography.headlineMedium,
                  color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                  text =
                      "Standalone ARM64 Native OpenCode v${diag?.bundledOpenCodeVersion ?: BuildConfig.OPENCODE_BUNDLED_VERSION}",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.secondary,
              )
            }
          }

          Text(
              text =
                  "Run the real OpenCode coding agent directly on your Android device — zero PC, zero Termux, zero root. Powered by bundled ARM64 musl binaries, ripgrep, git, and BusyBox.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          // Live Status Pill
          Surface(
              shape = RoundedCornerShape(50),
              color = statusColor.copy(alpha = 0.14f),
              border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f)),
          ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              if (state is EngineState.Starting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = statusColor,
                )
              } else {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusColor))
              }
              Text(
                  text =
                      when (state) {
                        EngineState.Stopped ->
                            if (diag?.canStartNativeEngine == true)
                                "ARM64 Engine Ready · 127.0.0.1:${BuildConfig.OPENCODE_PORT}"
                            else "Local Runtime Not Bundled / Non-ARM64"
                        is EngineState.Starting -> state.stage
                        is EngineState.Running -> "Running at ${state.url}"
                        is EngineState.Error -> state.message
                      },
                  style = MaterialTheme.typography.labelMedium,
                  color = statusColor,
              )
            }
          }

          Spacer(modifier = Modifier.height(4.dp))

          Button(
              onClick = onStartEngine,
              enabled = state !is EngineState.Starting,
              contentPadding = PaddingValues(vertical = 14.dp, horizontal = 20.dp),
              shape = RoundedCornerShape(14.dp),
              colors =
                  ButtonDefaults.buttonColors(
                      containerColor = MaterialTheme.colorScheme.primary,
                      contentColor = MaterialTheme.colorScheme.onPrimary,
                  ),
              modifier = Modifier.fillMaxWidth().testTag("start_engine_button"),
          ) {
            Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text =
                    if (state is EngineState.Starting) "Starting Engine..."
                    else stringResource(R.string.action_start_engine),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
          }
        }
      }

      // Error or Unbundled Build Diagnostic Callout
      if (state is EngineState.Error || (diag != null && !diag.canStartNativeEngine)) {
        val isError = state is EngineState.Error
        Card(
            shape = RoundedCornerShape(18.dp),
            colors =
                CardDefaults.cardColors(
                    containerColor =
                        if (isError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
                ),
            border =
                BorderStroke(
                    1.dp,
                    if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                    else MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f),
                ),
            modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
              modifier = Modifier.padding(16.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
                text =
                    if (isError) (state as EngineState.Error).message
                    else "Full ARM64 Engine Built in GitHub Actions",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text =
                    if (isError) {
                      (state as EngineState.Error).details
                    } else if (diag?.isArm64Device == false) {
                      "Detected CPU ABI: ${diag.deviceAbis.joinToString()}. The bundled native OpenCode binary executes on arm64-v8a Android phones."
                    } else {
                      "This preview APK was compiled without the ~260 MB ARM64 native binaries staged. Download the full bundled Debug or Release APK from your GitHub Actions workflow artifacts to launch `opencode serve` locally on-device."
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onOpenEngineDiagnostics,
                modifier = Modifier.testTag("open_diagnostics_button"),
            ) {
              Icon(
                  imageVector = Icons.Default.Memory,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text("Inspect Native Binaries & Logs")
            }
          }
        }
      }

      // Quick Telemetry Summary
      if (diag != null) {
        val presentCount = diag.binaries.count { it.isPresent }
        Card(
            shape = RoundedCornerShape(18.dp),
            colors =
                CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
              modifier = Modifier.fillMaxWidth().padding(16.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            MetricPill("ABI", diag.deviceAbis.firstOrNull() ?: "unknown")
            MetricPill("Binaries", "$presentCount / ${diag.binaries.size}")
            MetricPill("Bundle", formatMb(diag.totalBundledBytes))
            MetricPill("Port", "${BuildConfig.OPENCODE_PORT}")
          }
        }
      }

      // Optional Remote Server Connection Card
      Card(
          shape = RoundedCornerShape(18.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
                imageVector = Icons.Default.Cloud,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "Optional: Connect to Remote OpenCode Server",
                style = MaterialTheme.typography.titleMedium,
            )
          }
          OutlinedTextField(
              value = remoteInput,
              onValueChange = { remoteInput = it },
              singleLine = true,
              label = { Text("Server URL (e.g. http://192.168.1.50:4096)") },
              modifier = Modifier.fillMaxWidth().testTag("remote_url_input"),
          )
          OutlinedButton(
              onClick = { onConnectRemote(remoteInput) },
              enabled = remoteInput.trim().startsWith("http://") || remoteInput.trim().startsWith("https://"),
              modifier = Modifier.fillMaxWidth().testTag("connect_remote_button"),
          ) {
            Text("Open Remote Workbench")
          }
        }
      }
    }
  }
}

@Composable
private fun MetricPill(label: String, value: String) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = value,
        style = MaterialTheme.typography.labelMedium,
        fontFamily = JetBrainsMonoFontFamily,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.SemiBold,
    )
  }
}

internal fun formatMb(bytes: Long): String {
  if (bytes <= 0L) return "0 MB"
  val mb = bytes / (1024.0 * 1024.0)
  return if (mb >= 10.0) "${mb.toInt()} MB" else String.format("%.1f MB", mb)
}
