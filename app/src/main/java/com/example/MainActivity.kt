package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.OpencodeXTab
import com.example.ui.OpencodeXUiState
import com.example.ui.OpencodeXViewModel
import com.example.ui.screens.EngineScreen
import com.example.ui.screens.ShellScreen
import com.example.ui.screens.WorkbenchScreen
import com.example.ui.screens.WorkspaceScreen
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      MyApplicationTheme(darkTheme = true) {
        OpencodeXApp()
      }
    }
  }
}

private data class NavItem(
    val tab: OpencodeXTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
)

private val NAV_ITEMS =
    listOf(
        NavItem(
            OpencodeXTab.WORKBENCH,
            R.string.nav_workbench,
            Icons.Filled.Code,
            Icons.Outlined.Code,
            "nav_workbench",
        ),
        NavItem(
            OpencodeXTab.SHELL,
            R.string.nav_shell,
            Icons.Filled.Terminal,
            Icons.Outlined.Terminal,
            "nav_shell",
        ),
        NavItem(
            OpencodeXTab.FILES,
            R.string.nav_files,
            Icons.Filled.Folder,
            Icons.Outlined.Folder,
            "nav_files",
        ),
        NavItem(
            OpencodeXTab.ENGINE,
            R.string.nav_engine,
            Icons.Filled.Memory,
            Icons.Outlined.Memory,
            "nav_engine",
        ),
    )

@Composable
fun OpencodeXApp(viewModel: OpencodeXViewModel = viewModel()) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }
  val context = LocalContext.current

  // Request POST_NOTIFICATIONS cleanly on Android 13+ for foreground engine status notification
  val notificationPermLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

  LaunchedEffect(Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted =
          ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
              PackageManager.PERMISSION_GRANTED
      if (!granted) {
        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    }
  }

  LaunchedEffect(uiState.statusBanner) {
    val banner = uiState.statusBanner ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(banner)
    viewModel.dismissStatusBanner()
  }

  BackHandler(enabled = uiState.selectedTab != OpencodeXTab.WORKBENCH && uiState.openEditor == null) {
    viewModel.selectTab(OpencodeXTab.WORKBENCH)
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val useRail = maxWidth >= 600.dp

    if (useRail) {
      Scaffold(
          contentWindowInsets = WindowInsets.safeDrawing,
          snackbarHost = { SnackbarHost(snackbarHostState) },
      ) { innerPadding ->
        Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
          NavigationRail {
            NAV_ITEMS.forEach { item ->
              val selected = uiState.selectedTab == item.tab
              NavigationRailItem(
                  selected = selected,
                  onClick = { viewModel.selectTab(item.tab) },
                  icon = {
                    Icon(
                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                        contentDescription = stringResource(item.labelRes),
                    )
                  },
                  label = { Text(stringResource(item.labelRes)) },
                  modifier = Modifier.testTag(item.testTag),
              )
            }
          }
          Box(modifier = Modifier.weight(1f).fillMaxSize()) {
            OpencodeXTabContent(uiState = uiState, viewModel = viewModel)
          }
        }
      }
    } else {
      Scaffold(
          contentWindowInsets = WindowInsets.safeDrawing,
          snackbarHost = { SnackbarHost(snackbarHostState) },
          bottomBar = {
            NavigationBar {
              NAV_ITEMS.forEach { item ->
                val selected = uiState.selectedTab == item.tab
                NavigationBarItem(
                    selected = selected,
                    onClick = { viewModel.selectTab(item.tab) },
                    icon = {
                      Icon(
                          imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                          contentDescription = stringResource(item.labelRes),
                      )
                    },
                    label = { Text(stringResource(item.labelRes)) },
                    modifier = Modifier.testTag(item.testTag),
                )
              }
            }
          },
      ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
          OpencodeXTabContent(uiState = uiState, viewModel = viewModel)
        }
      }
    }
  }
}

@Composable
private fun OpencodeXTabContent(
    uiState: OpencodeXUiState,
    viewModel: OpencodeXViewModel,
) {
  when (uiState.selectedTab) {
    OpencodeXTab.WORKBENCH ->
        WorkbenchScreen(
            uiState = uiState,
            onStartEngine = viewModel::startLocalEngine,
            onStopEngine = viewModel::stopLocalEngine,
            onReload = viewModel::triggerWebViewReload,
            onConnectRemote = viewModel::connectRemoteUrl,
            onOpenEngineDiagnostics = { viewModel.selectTab(OpencodeXTab.ENGINE) },
        )
    OpencodeXTab.SHELL ->
        ShellScreen(
            uiState = uiState,
            onRunCommand = viewModel::runShellCommand,
            onClearHistory = viewModel::clearShellHistory,
        )
    OpencodeXTab.FILES ->
        WorkspaceScreen(
            uiState = uiState,
            onOpenDirectory = viewModel::openDirectory,
            onNavigateParent = viewModel::navigateToParentDirectory,
            onOpenFile = viewModel::openFileInEditor,
            onCreateFile = viewModel::createFile,
            onCreateFolder = viewModel::createFolder,
            onDeleteEntry = viewModel::deleteEntry,
            onSetActiveWorkspace = viewModel::setCurrentDirAsActiveWorkspace,
            onEditorContentChange = viewModel::updateEditorContent,
            onSaveEditor = viewModel::saveOpenFile,
            onCloseEditor = viewModel::closeEditor,
        )
    OpencodeXTab.ENGINE ->
        EngineScreen(
            uiState = uiState,
            onStartEngine = viewModel::startLocalEngine,
            onRestartEngine = viewModel::restartLocalEngine,
            onStopEngine = viewModel::stopLocalEngine,
            onClearLogs = viewModel::clearLogs,
            onSaveConfig = viewModel::saveProviderAndConfig,
        )
  }
}
