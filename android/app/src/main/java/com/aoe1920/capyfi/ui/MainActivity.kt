package com.aoe1920.capyfi.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.aoe1920.capyfi.BuildConfig
import com.aoe1920.capyfi.service.WifiHelper
import com.aoe1920.capyfi.ui.components.DebugInfoBottomSheet
import com.aoe1920.capyfi.ui.components.MitLicenseBottomSheet
import com.aoe1920.capyfi.ui.components.PermissionsBottomSheet
import com.aoe1920.capyfi.ui.components.UpdateBottomSheet
import com.aoe1920.capyfi.ui.screens.HomeScreen
import com.aoe1920.capyfi.ui.screens.LogsScreen
import com.aoe1920.capyfi.ui.screens.SettingsScreen
import com.aoe1920.capyfi.ui.theme.CapyFiAppTheme
import com.aoe1920.capyfi.ui.theme.CapyFiTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            CapyFiAppTheme {
                val colors = CapyFiTheme.colors
                val navController = rememberNavController()
                val snackbarHostState = remember { SnackbarHostState() }

                val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
                val profiles by viewModel.profiles.collectAsStateWithLifecycle()
                val logs by viewModel.logs.collectAsStateWithLifecycle()
                val autoCheckUpdates by viewModel.autoCheckUpdates.collectAsStateWithLifecycle()
                val permissions by viewModel.permissions.collectAsStateWithLifecycle()
                val showPermissions by viewModel.showPermissionsSheet.collectAsStateWithLifecycle()
                val showLicense by viewModel.showLicenseSheet.collectAsStateWithLifecycle()
                val showDebug by viewModel.showDebugSheet.collectAsStateWithLifecycle()
                val updateState by viewModel.updateState.collectAsStateWithLifecycle()

                val locationLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { viewModel.refreshPermissions() }

                val notifRequestStartedAt = remember { mutableLongStateOf(0L) }
                val notificationLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    viewModel.refreshPermissions()
                    if (!granted && System.currentTimeMillis() - notifRequestStartedAt.longValue < 350L) {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        }
                        runCatching { startActivity(intent) }
                    }
                }

                val requestLocation = {
                    locationLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }

                val requestNotification = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifRequestStartedAt.longValue = System.currentTimeMillis()
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        }
                        runCatching { startActivity(intent) }
                        Unit
                    }
                }

                val requestBattery = {
                    val intent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                    runCatching { startActivity(intent) }
                    Unit
                }

                LaunchedEffect(Unit) {
                    viewModel.snackbar.collectLatest { message ->
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(
                            message = message,
                            duration = SnackbarDuration.Short
                        )
                    }
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = colors.background,
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        ) { data ->
                            Snackbar(
                                snackbarData = data,
                                shape = RoundedCornerShape(16.dp),
                                containerColor = colors.onPrimaryContainer,
                                contentColor = colors.primaryContainer,
                                actionColor = colors.primary
                            )
                        }
                    }
                ) { innerPadding ->
                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_HOME,
                        modifier = Modifier.padding(innerPadding),
                        enterTransition = {
                            slideInHorizontally(tween(250)) { it / 4 } + fadeIn(tween(200))
                        },
                        exitTransition = {
                            slideOutHorizontally(tween(250)) { -it / 6 } + fadeOut(tween(180))
                        },
                        popEnterTransition = {
                            slideInHorizontally(tween(250)) { -it / 6 } + fadeIn(tween(200))
                        },
                        popExitTransition = {
                            slideOutHorizontally(tween(250)) { it / 4 } + fadeOut(tween(180))
                        }
                    ) {
                        composable(ROUTE_HOME) {
                            HomeScreen(
                                snapshot = snapshot,
                                profiles = profiles,
                                onTogglePause = viewModel::togglePause,
                                onCheckNow = viewModel::checkNow,
                                onToggleProfile = viewModel::toggleProfile,
                                onOpenLogs = { navController.navigate(ROUTE_LOGS) },
                                onOpenSettings = { navController.navigate(ROUTE_SETTINGS) }
                            )
                        }
                        composable(ROUTE_SETTINGS) {
                            SettingsScreen(
                                appVersion = BuildConfig.VERSION_NAME,
                                autoCheckUpdates = autoCheckUpdates,
                                permissions = permissions,
                                onBack = { navController.popBackStack() },
                                onToggleAutoCheckUpdates = viewModel::setAutoCheckUpdates,
                                onCheckUpdatesNow = { viewModel.checkForUpdates(force = true) },
                                onRequestBattery = requestBattery,
                                onRequestNotification = requestNotification,
                                onRequestLocation = requestLocation,
                                onOpenAutostart = { WifiHelper.openAutostartSettings(this@MainActivity) },
                                onOpenGitHub = viewModel::openGitHub,
                                onOpenLicense = viewModel::openLicenseSheet,
                                onVersionTap = viewModel::onVersionTap
                            )
                        }
                        composable(ROUTE_LOGS) {
                            LogsScreen(
                                entries = logs,
                                onBack = { navController.popBackStack() },
                                onShareLogs = viewModel::shareLogs,
                                onClearLogs = viewModel::clearLogs
                            )
                        }
                    }
                }

                if (showPermissions) {
                    PermissionsBottomSheet(
                        status = permissions,
                        onDismiss = viewModel::dismissPermissionsSheet,
                        onRequestLocation = requestLocation,
                        onRequestNotification = requestNotification,
                        onRequestBattery = requestBattery
                    )
                }

                if (showLicense) {
                    MitLicenseBottomSheet(onDismiss = viewModel::dismissLicenseSheet)
                }

                if (showDebug) {
                    DebugInfoBottomSheet(
                        appVersion = BuildConfig.VERSION_NAME,
                        activeSsid = snapshot.activeSsid,
                        onDismiss = viewModel::dismissDebugSheet
                    )
                }

                updateState.update?.let { update ->
                    UpdateBottomSheet(
                        update = update,
                        downloading = updateState.downloading,
                        progressPercent = updateState.progressPercent,
                        downloadedBytes = updateState.downloadedBytes,
                        totalBytes = updateState.totalBytes,
                        error = updateState.error,
                        onLater = viewModel::dismissUpdate,
                        onCancel = viewModel::cancelUpdateDownload,
                        onUpdate = viewModel::startUpdateDownload
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
    }

    companion object {
        private const val ROUTE_HOME = "home"
        private const val ROUTE_SETTINGS = "settings"
        private const val ROUTE_LOGS = "logs"
    }
}
