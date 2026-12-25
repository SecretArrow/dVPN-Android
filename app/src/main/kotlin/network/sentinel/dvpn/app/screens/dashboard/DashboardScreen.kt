package network.sentinel.dvpn.app.screens.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import network.sentinel.dvpn.app.MainViewModel
import network.sentinel.dvpn.app.R
import network.sentinel.dvpn.app.session.ActiveSessionState
import network.sentinel.dvpn.app.session.SessionEvent
import network.sentinel.dvpn.app.system.BatteryOptimizationHelper
import network.sentinel.dvpn.app.ui.common.components.ConfirmDialog
import network.sentinel.dvpn.app.ui.common.components.ConnectionStepIndicator
import network.sentinel.dvpn.app.ui.common.components.ErrorBanner
import network.sentinel.dvpn.app.ui.common.components.StatCard
import network.sentinel.dvpn.app.ui.common.util.CountryFlags
import network.sentinel.dvpn.app.ui.common.util.Formats
import network.sentinel.dvpn.app.ui.theme.LocalStatusColors
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.vpn.TunnelState

/**
 * Dashboard tab: the primary connect card (idle / connecting / connected /
 * failed), the wallet balance row, and situational banners (tunnel error,
 * power-save mode).
 *
 * Session state comes from the shared [MainViewModel]; balances are owned by
 * the screen-local [DashboardViewModel]. All connect actions go through
 * [onConnectNode], which routes through MainActivity's VPN consent gate.
 */
@Composable
fun DashboardScreen(
    mainViewModel: MainViewModel,
    onConnectNode: (NodeInfo) -> Unit,
    onPickNode: () -> Unit,
    dashboardViewModel: DashboardViewModel = hiltViewModel(),
) {
    val sessionState by mainViewModel.sessionState.collectAsStateWithLifecycle()
    val wallet by mainViewModel.wallet.collectAsStateWithLifecycle()
    val uiState by dashboardViewModel.uiState.collectAsStateWithLifecycle()

    // Re-check power-save mode whenever the screen resumes.
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var powerSaveMode by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                powerSaveMode = BatteryOptimizationHelper.isPowerSaveMode(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 1 Hz ticker so duration / escrow figures advance without user actions.
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sessionState.isConnected) {
        while (sessionState.isConnected) {
            nowMillis = System.currentTimeMillis()
            delay(1_000)
        }
    }

    var showDisconnectConfirm by remember { mutableStateOf(false) }
    if (showDisconnectConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.dashboard_disconnect_title),
            text = stringResource(R.string.dashboard_disconnect_text),
            confirmText = stringResource(R.string.action_disconnect),
            onConfirm = {
                showDisconnectConfirm = false
                mainViewModel.disconnect()
            },
            onDismiss = { showDisconnectConfirm = false },
            destructive = true,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.dashboard_title),
            style = MaterialTheme.typography.headlineMedium,
        )

        if (sessionState.tunnelState == TunnelState.ERROR) {
            ErrorBanner(
                title = stringResource(R.string.banner_server_unreachable_title),
                message = stringResource(R.string.banner_server_unreachable_text),
            )
        }
        if (powerSaveMode) {
            ErrorBanner(
                title = stringResource(R.string.banner_power_save_title),
                message = stringResource(R.string.banner_power_save_text),
                isError = false,
            )
        }

        when {
            uiState.isConnecting -> ConnectingCard(sessionState)
            uiState.isConnected -> ConnectedCard(
                sessionState = sessionState,
                nowMillis = nowMillis,
                onDisconnect = { showDisconnectConfirm = true },
            )
            uiState.hasFailed -> FailedCard(
                sessionState = sessionState,
                onRetry = {
                    sessionState.node?.let { node -> onConnectNode(node) }
                },
            )
            else -> IdleCard(
                lastNode = sessionState.node,
                walletExists = wallet != null,
                onPickNode = onPickNode,
                onQuickConnect = { node -> onConnectNode(node) },
            )
        }

        BalancesRow(
            uiState = uiState,
            walletExists = wallet != null,
            onRefresh = dashboardViewModel::refreshBalances,
        )
    }
}

/** Idle state: pick-a-node CTA plus quick reconnect to the last-used node. */
@Composable
private fun IdleCard(
    lastNode: NodeInfo?,
    walletExists: Boolean,
    onPickNode: () -> Unit,
    onQuickConnect: (NodeInfo) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = stringResource(R.string.dashboard_idle_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = if (walletExists) {
                    stringResource(R.string.dashboard_idle_pick_node)
                } else {
                    stringResource(R.string.dashboard_idle_need_wallet)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (lastNode != null) {
                FilledTonalButton(onClick = { onQuickConnect(lastNode) }) {
                    Text(
                        stringResource(
                            R.string.dashboard_idle_reconnect,
                            CountryFlags.flag(lastNode.country),
                            lastNode.country,
                        ),
                    )
                }
            }
            Button(onClick = onPickNode, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.dashboard_idle_browse_nodes))
            }
        }
    }
}

/** Connecting state: spinner + the live step indicator from SessionEvent. */
@Composable
private fun ConnectingCard(sessionState: ActiveSessionState) {
    val steps = remember {
        listOf(
            "Preparing connection…",
            "Opening payment channel…",
            "Opening node session…",
            "Starting tunnel…",
        )
    }
    val currentIndex = when (sessionState.event) {
        is SessionEvent.ConnectingToNode -> 0
        is SessionEvent.OpeningChannel -> 1
        is SessionEvent.OpeningSession -> 2
        is SessionEvent.StartingTunnel, is SessionEvent.Reconnecting -> 3
        else -> 0
    }
    val reconnectAttempt = (sessionState.event as? SessionEvent.Reconnecting)?.attempt
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(44.dp),
                color = LocalStatusColors.current.connecting,
            )
            Text(
                text = if (reconnectAttempt != null) {
                    stringResource(R.string.dashboard_reconnecting, reconnectAttempt)
                } else {
                    stringResource(R.string.dashboard_connecting_title)
                },
                style = MaterialTheme.typography.titleLarge,
            )
            sessionState.node?.let { node ->
                Text(
                    text = "${CountryFlags.flag(node.country)} ${node.country} • ${node.uri}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ConnectionStepIndicator(
                steps = steps,
                currentIndex = currentIndex,
            )
        }
    }
}

/** Connected state: node, egress IP, live stats, consumption and escrow bar. */
@Composable
private fun ConnectedCard(
    sessionState: ActiveSessionState,
    nowMillis: Long,
    onDisconnect: () -> Unit,
) {
    val node = sessionState.node
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = LocalStatusColors.current.connectedContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.dashboard_connected_a11y),
                    tint = LocalStatusColors.current.connected,
                    modifier = Modifier.size(36.dp),
                )
                Column {
                    Text(
                        text = stringResource(R.string.dashboard_connected_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = LocalStatusColors.current.connected,
                    )
                    node?.let {
                        Text(
                            text = "${CountryFlags.flag(it.country)} ${it.country}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }

            sessionState.egressIp?.let { ip ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Language,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.dashboard_egress_ip, ip),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            val stats = sessionState.stats
            if (stats != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StatCard(
                        label = stringResource(R.string.stat_downloaded),
                        value = Formats.formatBytes(stats.rxBytes),
                        icon = Icons.Filled.CloudDownload,
                        modifier = Modifier.weight(1f),
                    )
                    StatCard(
                        label = stringResource(R.string.stat_uploaded),
                        value = Formats.formatBytes(stats.txBytes),
                        icon = Icons.Filled.CloudUpload,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = stringResource(
                        R.string.dashboard_session_time,
                        Formats.formatDuration(
                            ((nowMillis - (sessionState.startedAtMillis ?: stats.startedAtMillis)) / 1000L)
                                .coerceAtLeast(0),
                        ),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            val consumption = sessionState.consumption
            if (consumption != null) {
                Text(
                    text = stringResource(
                        R.string.dashboard_owed,
                        Formats.formatDvpn(consumption.owedBaseUnits),
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            val ledger = sessionState.ledger
            val escrow = ledger?.escrowBaseUnits
            val used = ledger?.cumulativeBaseUnits
            if (escrow != null && used != null) {
                val remaining = if (used >= escrow) 0uL else escrow - used
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(
                            R.string.dashboard_escrow_remaining,
                            Formats.formatDvpn(remaining),
                        ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    LinearProgressIndicator(
                        progress = {
                            Formats.percentFraction(remaining, escrow)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.action_disconnect))
            }
        }
    }
}

/** Failed state: error message plus retry against the same node. */
@Composable
private fun FailedCard(
    sessionState: ActiveSessionState,
    onRetry: () -> Unit,
) {
    val message = (sessionState.event as? SessionEvent.Failed)?.message
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = LocalStatusColors.current.errorContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.dashboard_failed_title),
                style = MaterialTheme.typography.titleLarge,
                color = LocalStatusColors.current.error,
            )
            message?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalStatusColors.current.error,
                )
            }
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_retry))
            }
        }
    }
}

/** SOL + DVPN stat cards with a manual refresh; hidden when no wallet. */
@Composable
private fun BalancesRow(
    uiState: DashboardUiState,
    walletExists: Boolean,
    onRefresh: () -> Unit,
) {
    if (!walletExists) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatCard(
            label = stringResource(R.string.stat_sol_balance),
            value = uiState.balances?.solLamports?.let { Formats.formatSol(it) }
                ?: stringResource(R.string.stat_unknown),
            icon = Icons.Filled.AccountBalanceWallet,
            modifier = Modifier.weight(1f),
        )
        StatCard(
            label = stringResource(R.string.stat_dvpn_balance),
            value = uiState.balances?.dvpnBaseUnits?.let { Formats.formatDvpn(it) }
                ?: stringResource(R.string.stat_unknown),
            icon = Icons.Filled.Shield,
            modifier = Modifier.weight(1f),
        )
        if (uiState.balancesRefreshing) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.action_refresh_balances),
                )
            }
        }
    }
    uiState.balancesError?.let { error ->
        ErrorBanner(
            title = stringResource(R.string.banner_balance_error_title),
            message = error,
        )
    }
}
