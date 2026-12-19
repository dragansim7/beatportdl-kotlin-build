package com.example

import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ui.navigation.DashboardRoute
import com.example.ui.navigation.LoginRoute
import com.example.ui.navigation.SettingsRoute
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.BeatportViewModel
import com.example.ui.state.BeatportViewModelFactory
import com.example.ui.state.UiEvent
import com.example.ui.theme.BeatportDLTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            BeatportDLTheme {
                val navController = rememberNavController()
                val viewModel: BeatportViewModel = viewModel(
                    factory = BeatportViewModelFactory(applicationContext),
                )

                val authState by viewModel.authState.collectAsStateWithLifecycle()
                val dashboardState by viewModel.dashboardState.collectAsStateWithLifecycle()
                val settingsState by viewModel.settingsState.collectAsStateWithLifecycle()
                val historyState by viewModel.historyState.collectAsStateWithLifecycle()

                LaunchedEffect(viewModel) {
                    viewModel.events.collect { event ->
                        when (event) {
                            is UiEvent.Toast -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    event.message,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                            is UiEvent.NavigateToDashboard -> {
                                navController.navigate(DashboardRoute) {
                                    popUpTo(LoginRoute) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                            is UiEvent.NavigateToLogin -> {
                                navController.navigate(LoginRoute) {
                                    popUpTo(0) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        }
                    }
                }

                val initialStartRoute = androidx.compose.runtime.remember {
                    if (authState.isAuthenticated) DashboardRoute else LoginRoute
                }

                NavHost(
                    navController = navController,
                    startDestination = initialStartRoute,
                ) {
                    composable<LoginRoute> {
                        LoginScreen(
                            state = authState,
                            onUsernameChanged = viewModel::onUsernameChanged,
                            onPasswordChanged = viewModel::onPasswordChanged,
                            onSubmit = viewModel::loginAndSave,
                        )
                    }

                    composable<DashboardRoute> {
                        DashboardScreen(
                            state = dashboardState,
                            settings = settingsState,
                            history = historyState,
                            signedInUsername = authState.savedUsername,
                            onUrlChanged = viewModel::onUrlChanged,
                            onClearUrl = viewModel::clearUrl,
                            onQualitySelected = viewModel::onQualitySelected,
                            onStartDownload = viewModel::startDownload,
                            onCancelDownload = viewModel::cancelActiveDownload,
                            onOpenSettings = { navController.navigate(SettingsRoute) },
                            onLogout = viewModel::logout,
                            onStoragePermissionDenied = viewModel::reportStoragePermissionDenied,
                        )
                    }

                    composable<SettingsRoute> {
                        SettingsScreen(
                            settings = settingsState,
                            signedInUsername = authState.savedUsername,
                            historyCount = historyState.size,
                            onBack = { navController.popBackStack() },
                            onDefaultQualityChanged = viewModel::updateDefaultQuality,
                            onDownloadSubfolderSaved = viewModel::updateDownloadSubfolder,
                            onNotificationsToggled = viewModel::updateNotificationsEnabled,
                            onClearTokenCache = viewModel::invalidateTokenCache,
                            onClearHistory = viewModel::clearDownloadHistory,
                            onLogout = viewModel::logout,
                        )
                    }
                }
            }
        }
    }
}
