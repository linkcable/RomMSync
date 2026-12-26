package com.rommsync.app.ui.navigation

import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.rommsync.app.ui.activity.ActivityScreen
import com.rommsync.app.ui.conflict.ConflictListScreen
import com.rommsync.app.ui.conflict.ConflictReviewScreen
import com.rommsync.app.ui.dashboard.DashboardScreen
import com.rommsync.app.ui.emulators.EmulatorsScreen
import com.rommsync.app.ui.library.LibraryScreen
import com.rommsync.app.ui.onboarding.OnboardingScreen

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val LIBRARY = "library"
    const val EMULATORS = "emulators"
    const val ACTIVITY = "activity"
    const val CONFLICTS = "conflicts"
    const val CONFLICT = "conflict/{id}"
    const val ROM_ROOT = "rom_root"
    fun conflict(id: Long) = "conflict/$id"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab(Routes.HOME, "Home", Icons.Rounded.Dashboard),
    Tab(Routes.LIBRARY, "Library", Icons.Rounded.VideoLibrary),
    Tab(Routes.EMULATORS, "Emulators", Icons.Rounded.SportsEsports),
    Tab(Routes.ACTIVITY, "Activity", Icons.Rounded.History),
)

/**
 * App shell. Bottom navigation in portrait; a side rail in landscape (the AYN Thor's 16:9 top
 * screen), which keeps more vertical room for content. L1/R1 cycle tabs on a controller.
 */
@Composable
fun AppNavigation(
    nav: NavHostController,
    onboarded: Boolean,
    conflictCount: Int,
    companionActive: Boolean,
    /** Set for installs that never chose a ROMs folder (upgrades from 0.0.1). */
    needsRomRoot: Boolean = false,
) {
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showNav = route in TABS.map { it.route }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    fun go(target: String) = nav.navigate(target) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }

    val shoulderNav = Modifier.onPreviewKeyEvent { ev ->
        if (!showNav || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val idx = TABS.indexOfFirst { it.route == route }
        when (ev.key.nativeKeyCode) {
            KeyEvent.KEYCODE_BUTTON_R1 -> { go(TABS[(idx + 1) % TABS.size].route); true }
            KeyEvent.KEYCODE_BUTTON_L1 -> { go(TABS[(idx - 1 + TABS.size) % TABS.size].route); true }
            else -> false
        }
    }

    androidx.compose.runtime.LaunchedEffect(needsRomRoot, route) {
        if (needsRomRoot && route != null && route != Routes.ROM_ROOT && route != Routes.ONBOARDING) {
            nav.navigate(Routes.ROM_ROOT) { launchSingleTop = true }
        }
    }

    Row(Modifier.fillMaxSize().then(shoulderNav)) {
        if (showNav && landscape) {
            NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                TABS.forEach { t ->
                    NavigationRailItem(
                        selected = route == t.route, onClick = { go(t.route) },
                        icon = { TabIcon(t, conflictCount) }, label = { Text(t.label) },
                    )
                }
            }
        }
        Scaffold(
            modifier = Modifier.weight(1f),
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (showNav && !landscape) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        TABS.forEach { t ->
                            NavigationBarItem(
                                selected = route == t.route, onClick = { go(t.route) },
                                icon = { TabIcon(t, conflictCount) }, label = { Text(t.label) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = nav,
                startDestination = if (onboarded) Routes.HOME else Routes.ONBOARDING,
                // Tab screens apply `padding` themselves; full-screen routes (conflicts) run their own
                // Scaffold and need the status-bar inset, so nothing is consumed here.
                enterTransition = { fadeIn() }, exitTransition = { fadeOut() },
            ) {
                composable(Routes.ONBOARDING) {
                    OnboardingScreen(onDone = { nav.navigate(Routes.HOME) { popUpTo(Routes.ONBOARDING) { inclusive = true } } })
                }
                composable(Routes.HOME) {
                    DashboardScreen(padding, onOpenConflicts = { nav.navigate(Routes.CONFLICTS) }, companionActive = companionActive)
                }
                composable(Routes.ROM_ROOT) {
                    com.rommsync.app.ui.romroot.RomRootScreen(onDone = {
                        nav.navigate(Routes.HOME) { popUpTo(Routes.ROM_ROOT) { inclusive = true } }
                    })
                }
                composable(Routes.LIBRARY) { LibraryScreen(padding) }
                composable(Routes.EMULATORS) { EmulatorsScreen(padding) }
                composable(Routes.ACTIVITY) { ActivityScreen(padding) }
                composable(Routes.CONFLICTS) {
                    ConflictListScreen(
                        onOpen = { nav.navigate(Routes.conflict(it)) { popUpTo(Routes.CONFLICTS) { inclusive = true } } },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    Routes.CONFLICT,
                    arguments = listOf(navArgument("id") { type = NavType.LongType }),
                    deepLinks = listOf(navDeepLink { uriPattern = "rommsync://conflicts/{id}" }),
                ) {
                    ConflictReviewScreen(onBack = { if (!nav.popBackStack()) go(Routes.HOME) })
                }
            }
        }
    }
}

@Composable
private fun TabIcon(t: Tab, conflicts: Int) {
    if (t.route == Routes.HOME && conflicts > 0) {
        BadgedBox(badge = { Badge { Text("$conflicts") } }) { Icon(t.icon, t.label) }
    } else Icon(t.icon, t.label)
}
