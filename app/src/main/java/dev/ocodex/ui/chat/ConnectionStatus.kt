package dev.ocodex.ui.chat

import androidx.compose.ui.graphics.Color
import dev.ocodex.engine.AgentMode
import dev.ocodex.engine.EngineState
import dev.ocodex.ui.ChatUiState
import dev.ocodex.ui.theme.OpencodePalette

/**
 * Unified three-state connection indicator across the entire app:
 * - [CONNECTED] -> Green
 * - [CONNECTING] -> Yellow
 * - [DISCONNECTED] -> Red
 */
enum class ConnectionIndicatorState {
  CONNECTED,
  CONNECTING,
  DISCONNECTED,
}

data class ConnectionIndicatorInfo(
    val state: ConnectionIndicatorState,
    val label: String,
)

fun resolveConnectionIndicator(state: ChatUiState): ConnectionIndicatorInfo =
    when (state.providerConfig.agentMode) {
      AgentMode.BYOAK_HARNESS ->
          when {
            state.engine.state is EngineState.Running ->
                ConnectionIndicatorInfo(ConnectionIndicatorState.CONNECTED, "Connected")
            state.engine.state is EngineState.Starting || state.setup.isRunning ->
                ConnectionIndicatorInfo(ConnectionIndicatorState.CONNECTING, "Connecting…")
            else ->
                ConnectionIndicatorInfo(ConnectionIndicatorState.DISCONNECTED, "Disconnected")
          }
      AgentMode.BYOAK_DIRECT ->
          if (state.byoakConfig != null) {
            ConnectionIndicatorInfo(ConnectionIndicatorState.CONNECTED, "Connected")
          } else {
            ConnectionIndicatorInfo(ConnectionIndicatorState.DISCONNECTED, "Disconnected")
          }
      AgentMode.OPENCODE ->
          when {
            state.isServerConnected ->
                ConnectionIndicatorInfo(ConnectionIndicatorState.CONNECTED, "Connected")
            state.engine.state is EngineState.Starting ||
                state.setup.isRunning ||
                (state.engine.state is EngineState.Running && !state.engine.bridgeOnly) ->
                ConnectionIndicatorInfo(ConnectionIndicatorState.CONNECTING, "Connecting…")
            else ->
                ConnectionIndicatorInfo(ConnectionIndicatorState.DISCONNECTED, "Disconnected")
          }
    }

fun ConnectionIndicatorState.colorFor(palette: OpencodePalette): Color =
    when (this) {
      ConnectionIndicatorState.CONNECTED -> palette.green
      ConnectionIndicatorState.CONNECTING -> palette.amber
      ConnectionIndicatorState.DISCONNECTED -> palette.red
    }
