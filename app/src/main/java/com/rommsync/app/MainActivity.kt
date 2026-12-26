package com.rommsync.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import com.rommsync.app.ui.dashboard.DashboardViewModel
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.rommsync.app.data.local.dao.PendingConflictDao
import com.rommsync.app.data.prefs.ScreenMode
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.ui.dualscreen.CompanionPanel
import com.rommsync.app.ui.dualscreen.DualScreenController
import com.rommsync.app.ui.navigation.AppNavigation
import com.rommsync.app.ui.navigation.Routes
import com.rommsync.app.ui.theme.RomMSyncTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var prefs: SecurePrefs
    @Inject lateinit var conflictDao: PendingConflictDao

    private var navController: NavHostController? = null

    private lateinit var dualScreen: DualScreenController

    /**
     * Activity-scoped so the companion can use it: hiltViewModel() can't run inside a
     * Presentation (its context is a display context, not the Hilt activity).
     */
    private val companionVm: DashboardViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        )
        super.onCreate(savedInstanceState)

        // Bottom-screen companion (AYN Thor). Shares ViewModels with the main screen.
        dualScreen = DualScreenController(this) {
            val settings by prefs.settings.collectAsStateWithLifecycle()
            RomMSyncTheme(settings.themeMode, settings.dynamicColor) {
                CompanionPanel(onOpenConflicts = { navController?.navigate(Routes.CONFLICTS) }, vm = companionVm)
            }
        }

        setContent {
            val settings by prefs.settings.collectAsStateWithLifecycle()
            val conflicts by conflictDao.observeCount().collectAsStateWithLifecycle(0)
            val companionActive by dualScreen.active.collectAsStateWithLifecycle()
            val nav = rememberNavController().also { navController = it }

            // The companion only appears after onboarding, and only in Dual mode.
            LaunchedEffect(settings.screenMode, settings.onboardingComplete) {
                dualScreen.setEnabled(settings.screenMode == ScreenMode.DUAL && settings.onboardingComplete)
            }

            RomMSyncTheme(settings.themeMode, settings.dynamicColor) {
                AppNavigation(
                    nav = nav,
                    onboarded = settings.onboardingComplete,
                    conflictCount = conflicts,
                    companionActive = companionActive,
                    needsRomRoot = settings.onboardingComplete && settings.mirrorRomsEnabled && !settings.romRootConfirmed,
                )
            }
        }
    }

    /** Notification taps while the app is open (singleTop) arrive here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        navController?.handleDeepLink(intent)
    }
}
