package network.sentinel.dvpn.app.screens.nodes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import network.sentinel.dvpn.app.MainViewModel
import network.sentinel.dvpn.app.R
import network.sentinel.dvpn.app.session.SessionEvent
import network.sentinel.dvpn.app.ui.common.components.ConfirmDialog
import network.sentinel.dvpn.app.ui.common.components.ErrorBanner
import network.sentinel.dvpn.app.ui.common.util.CountryFlags
import network.sentinel.dvpn.app.ui.common.util.Formats
import network.sentinel.dvpn.app.ui.theme.LocalStatusColors
import network.sentinel.dvpn.core.sentinel.model.NodeInfo

/**
 * Nodes tab: searchable, sortable list of on-chain Sentinel nodes with a
 * live health badge and price per GB for each. Connecting is routed through
 * [onConnectNode] (MainActivity's VPN consent gate); tapping Connect while
 * another node's session is active first asks for confirmation.
 */
@Composable
fun NodesScreen(
    mainViewModel: MainViewModel,
    onConnectNode: (NodeInfo) -> Unit,
    nodesViewModel: NodesViewModel = hiltViewModel(),
) {
    val uiState by nodesViewModel.state.collectAsStateWithLifecycle()
    val sessionState by mainViewModel.sessionState.collectAsStateWithLifecycle()

    // Node the user tapped while another session is active (confirm dialog).
    var switchCandidate by remember { mutableStateOf<NodeInfo?>(null) }
    if (switchCandidate != null) {
        val candidate = switchCandidate
        ConfirmDialog(
            title = stringResource(R.string.nodes_switch_title),
            text = stringResource(R.string.nodes_switch_text),
            confirmText = stringResource(R.string.action_disconnect_and_connect),
            onConfirm = {
                switchCandidate = null
                mainViewModel.disconnect()
                candidate?.let(onConnectNode)
            },
            onDismiss = { switchCandidate = null },
            destructive = true,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.nodes_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(top = 12.dp),
        )

        when (val state = uiState) {
            is NodesUiState.Loading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.nodes_loading),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            is NodesUiState.Data -> NodesList(
                state = state,
                sessionEvent = sessionState.event,
                connectedPda = sessionState.node?.pda?.toBase58(),
                onSearch = nodesViewModel::search,
                onSort = nodesViewModel::sort,
                onRefresh = nodesViewModel::refresh,
                onConnect = { node ->
                    val connectedNodePda = sessionState.node?.pda?.toBase58()
                    when {
                        sessionState.event is SessionEvent.Connected &&
                            connectedNodePda == node.pda.toBase58() -> Unit // already connected here
                        sessionState.event is SessionEvent.Connected -> switchCandidate = node
                        else -> onConnectNode(node)
                    }
                },
            )
        }
    }
}

/** Search bar + sort chips + refresh + the (possibly empty) node list. */
@Composable
private fun NodesList(
    state: NodesUiState.Data,
    sessionEvent: SessionEvent,
    connectedPda: String?,
    onSearch: (String) -> Unit,
    onSort: (SortBy) -> Unit,
    onRefresh: () -> Unit,
    onConnect: (NodeInfo) -> Unit,
) {
    val connecting = sessionEvent is SessionEvent.ConnectingToNode ||
        sessionEvent is SessionEvent.OpeningChannel ||
        sessionEvent is SessionEvent.OpeningSession ||
        sessionEvent is SessionEvent.StartingTunnel

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = state.query,
            onValueChange = onSearch,
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.nodes_search_hint)) },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null)
            },
            singleLine = true,
        )
        if (state.refreshing) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.action_refresh_nodes),
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.SwapVert,
            contentDescription = stringResource(R.string.nodes_sort_a11y),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SortBy.entries.forEach { option ->
            FilterChip(
                selected = state.sort == option,
                onClick = { onSort(option) },
                label = { Text(option.label) },
            )
        }
    }

    state.error?.let { error ->
        ErrorBanner(
            title = stringResource(R.string.nodes_error_title),
            message = error,
        )
    }

    val visible = state.filtered
    if (visible.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(
                        if (state.items.isEmpty()) R.string.nodes_empty else R.string.nodes_no_match,
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.items.isEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onRefresh) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }
        }
        return
    }

    // While a connect flow is running the buttons are disabled; say WHY so
    // a disabled Connect never looks like a dead button.
    if (connecting) {
        Text(
            text = stringResource(R.string.nodes_connecting_banner),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(visible, key = { it.pda }) { item ->
            NodeRow(
                item = item,
                connecting = connecting,
                connectedHere = connectedPda == item.pda &&
                    sessionEvent is SessionEvent.Connected,
                onConnect = { onConnect(item.node) },
            )
        }
    }
}

/** A single node card: flag + country, uri, price, health, protocol, action. */
@Composable
private fun NodeRow(
    item: NodeUiItem,
    connecting: Boolean,
    connectedHere: Boolean,
    onConnect: () -> Unit,
) {
    androidx.compose.material3.Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = CountryFlags.flag(item.country),
                    style = MaterialTheme.typography.headlineMedium,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.country,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        HealthDot(healthy = item.healthy)
                    }
                    Text(
                        text = item.uri,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = onConnect,
                    enabled = !connecting && !connectedHere,
                ) {
                    if (connecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = when {
                            connectedHere -> stringResource(R.string.nodes_connected)
                            connecting -> stringResource(R.string.nodes_connecting)
                            else -> stringResource(R.string.action_connect)
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.nodes_price_per_gb,
                        String.format(java.util.Locale.US, "%.4f", item.pricePerGbDvpn),
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (item.wireguard) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = "WireGuard",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
                // Remaining protocol badges (V2Ray, OpenVPN, AmneziaWG, ...).
                item.protocols
                    .filter { it != "WireGuard" }
                    .forEach { protocol ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = protocol,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
            }
        }
    }
}

/** Green/red/unknown health dot with a localized content description. */
@Composable
private fun HealthDot(healthy: Boolean?) {
    val status = LocalStatusColors.current
    val (color, description) = when (healthy) {
        true -> status.connected to stringResource(R.string.nodes_health_ok)
        false -> status.error to stringResource(R.string.nodes_health_down)
        null -> MaterialTheme.colorScheme.outline to stringResource(R.string.nodes_health_unknown)
    }
    Surface(
        color = color,
        shape = CircleShape,
        modifier = Modifier
            .size(10.dp)
            .semantics { contentDescription = description },
    ) {}
}
