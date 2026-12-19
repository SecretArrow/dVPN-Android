package network.sentinel.dvpn.app.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import network.sentinel.dvpn.app.MainViewModel
import network.sentinel.dvpn.app.R
import network.sentinel.dvpn.app.screens.dashboard.DashboardScreen
import network.sentinel.dvpn.app.screens.nodes.NodesScreen
import network.sentinel.dvpn.app.screens.settings.SettingsScreen
import network.sentinel.dvpn.app.screens.wallet.WalletScreen
import network.sentinel.dvpn.core.sentinel.model.NodeInfo

/** Bottom bar entry: route instance, label, icon. */
private data class TopLevelDestination(
    val route: Screen,
    val labelRes: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

private val topLevelDestinations = listOf(
    TopLevelDestination(Screen.Dashboard, R.string.nav_dashboard, Icons.Filled.Shield),
    TopLevelDestination(Screen.Nodes, R.string.nav_nodes, Icons.AutoMirrored.Filled.List),
    TopLevelDestination(Screen.Wallet, R.string.nav_wallet, Icons.Filled.AccountBalanceWallet),
    TopLevelDestination(Screen.Settings, R.string.nav_settings, Icons.Filled.Settings),
)

/**
 * Root composable: Material 3 scaffold with a bottom [NavigationBar] and a
 * type-safe [NavHost] hosting the four top-level screens. Each screen owns
 * its HiltViewModel; [MainViewModel] is passed in only for session-wide
 * concerns shared across tabs. [onConnectNode] is the single connect entry
 * point, provided by MainActivity so the Android VPN consent dialog is
 * handled in one place before the session starts.
 */
@Composable
fun DvpnApp(
    mainViewModel: MainViewModel,
    onConnectNode: (NodeInfo) -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    Scaffold(
        bottomBar = {
            NavigationBar {
                topLevelDestinations.forEach { destination ->
                    // hasRoute needs the KClass; navigate needs the instance.
                    val selected = currentDestination?.hierarchy?.any {
                        it.hasRoute(destination.route::class)
                    } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            // Navigate with the route INSTANCE (data object);
                            // passing the KClass makes kotlinx.serialization
                            // try to serialize ClassReference and crash.
                            navController.navigate(destination.route) {
                                // Single top: re-selecting the current tab never stacks duplicates.
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = destination.icon,
                                contentDescription = null, // label is announced instead
                            )
                        },
                        label = { Text(stringResource(destination.labelRes)) },
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Screen.Dashboard,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable<Screen.Dashboard> {
                DashboardScreen(
                    mainViewModel = mainViewModel,
                    onConnectNode = onConnectNode,
                    onPickNode = { navController.navigate(Screen.Nodes) },
                )
            }
            composable<Screen.Nodes> {
                NodesScreen(
                    mainViewModel = mainViewModel,
                    onConnectNode = onConnectNode,
                )
            }
            composable<Screen.Wallet> {
                WalletScreen(mainViewModel = mainViewModel)
            }
            composable<Screen.Settings> {
                SettingsScreen()
            }
        }
    }
}
