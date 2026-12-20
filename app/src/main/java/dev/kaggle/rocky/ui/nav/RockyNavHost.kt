package dev.kaggle.rocky.ui.nav

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.kaggle.rocky.ui.editor.NotebookEditorScreen
import dev.kaggle.rocky.ui.home.HomeScreen
import dev.kaggle.rocky.ui.library.LibraryScreen
import dev.kaggle.rocky.ui.notebook.NotebookScreen
import dev.kaggle.rocky.ui.settings.SettingsScreen
import dev.kaggle.rocky.ui.work.WorkScreen
import kotlinx.coroutines.flow.StateFlow

object Routes {
    const val HOME = "home"
    const val WORK = "work"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val NOTEBOOK = "notebook/{owner}/{slug}"
    const val EDITOR = "editor/{owner}/{slug}"

    fun notebook(owner: String, slug: String): String = "notebook/$owner/$slug"
    fun editor(owner: String, slug: String): String = "editor/$owner/$slug"
}

private data class TabItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

private val TABS = listOf(
    TabItem(Routes.HOME, "Jelajah", Icons.Outlined.Explore),
    TabItem(Routes.WORK, "Milik Saya", Icons.Outlined.Code),
    TabItem(Routes.LIBRARY, "Pustaka", Icons.Outlined.Bookmarks),
    TabItem(Routes.SETTINGS, "Setelan", Icons.Outlined.Settings),
)

@Composable
fun RockyNavHost(
    deepLinks: StateFlow<String?>,
    onDeepLinkConsumed: () -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = TABS.any { it.route == currentRoute }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = androidx.compose.ui.unit.Dp.Hairline,
                ) {
                    TABS.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                if (currentRoute == tab.route) return@NavigationBarItem
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label, maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.HOME,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            composable(Routes.HOME) {
                HomeScreen(
                    onOpenNotebook = { owner, slug ->
                        navController.navigate(Routes.notebook(owner, slug))
                    },
                )
            }
            composable(Routes.WORK) {
                WorkScreen(
                    onOpenNotebook = { owner, slug ->
                        navController.navigate(Routes.notebook(owner, slug))
                    },
                )
            }
            composable(Routes.LIBRARY) {
                LibraryScreen(
                    onOpenNotebook = { owner, slug ->
                        navController.navigate(Routes.notebook(owner, slug))
                    },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsScreen()
            }
            composable(
                route = Routes.NOTEBOOK,
                arguments = listOf(
                    navArgument("owner") { type = NavType.StringType },
                    navArgument("slug") { type = NavType.StringType },
                ),
            ) { entry ->
                val owner = entry.arguments?.getString("owner").orEmpty()
                val slug = entry.arguments?.getString("slug").orEmpty()
                NotebookScreen(
                    owner = owner,
                    slug = slug,
                    onBack = { navController.popBackStack() },
                    onOpenEditor = { navController.navigate(Routes.editor(owner, slug)) },
                    onOpenNotebook = { nextOwner, nextSlug ->
                        navController.navigate(Routes.notebook(nextOwner, nextSlug))
                    },
                )
            }
            composable(
                route = Routes.EDITOR,
                arguments = listOf(
                    navArgument("owner") { type = NavType.StringType },
                    navArgument("slug") { type = NavType.StringType },
                ),
            ) { entry ->
                val owner = entry.arguments?.getString("owner").orEmpty()
                val slug = entry.arguments?.getString("slug").orEmpty()
                NotebookEditorScreen(
                    owner = owner,
                    slug = slug,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }

    LaunchedEffect(navController) {
        deepLinks.collect { route ->
            if (route != null) {
                navController.navigate(route) { launchSingleTop = true }
                onDeepLinkConsumed()
            }
        }
    }
}
