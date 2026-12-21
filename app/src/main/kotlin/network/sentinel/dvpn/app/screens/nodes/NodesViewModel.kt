package network.sentinel.dvpn.app.screens.nodes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import network.sentinel.dvpn.app.session.ActiveSessionState
import network.sentinel.dvpn.app.session.SessionOrchestrator
import network.sentinel.dvpn.core.sentinel.discovery.NodeDiscovery
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import javax.inject.Inject

/** Sort options offered by the nodes list. */
enum class SortBy(val label: String) {
    COUNTRY("Country A–Z"),
    PRICE_PER_GB("Price / GB"),
}

/** One rendered node row; health/protocols resolved from discovery data. */
data class NodeUiItem(
    val pda: String,
    val country: String,
    val uri: String,
    val pricePerGbDvpn: Double,
    val healthy: Boolean?,
    val wireguard: Boolean,
    /** Display names of every protocol the node supports on-chain. */
    val protocols: List<String>,
    val node: NodeInfo,
)

/** Immutable states of the nodes list. */
sealed interface NodesUiState {
    data object Loading : NodesUiState

    data class Data(
        val items: List<NodeUiItem>,
        val query: String,
        val sort: SortBy,
        val refreshing: Boolean,
        val error: String?,
    ) : NodesUiState {
        val filtered: List<NodeUiItem>
            get() {
                val q = query.trim().lowercase()
                val matched = if (q.isEmpty()) items else items.filter {
                    it.country.lowercase().contains(q) || it.uri.lowercase().contains(q)
                }
                return when (sort) {
                    SortBy.COUNTRY -> matched.sortedBy { it.country }
                    SortBy.PRICE_PER_GB -> matched.sortedBy { it.pricePerGbDvpn }
                }
            }
    }
}

/**
 * Nodes tab ViewModel: loads listed nodes from the Sentinel program via
 * [NodeDiscovery], augments each with a health probe, and applies search +
 * sort on top. The active session (from [SessionOrchestrator]) is exposed so
 * rows can show "Connected here / connected elsewhere" affordances.
 */
@HiltViewModel
class NodesViewModel @Inject constructor(
    private val nodeDiscovery: NodeDiscovery,
    private val environment: SentinelEnvironment,
    sessionOrchestrator: SessionOrchestrator,
) : ViewModel() {

    private val _state = MutableStateFlow<NodesUiState>(NodesUiState.Loading)
    val state: StateFlow<NodesUiState> = _state.asStateFlow()

    /** Live session state, for connect button states on rows. */
    val sessionState: StateFlow<ActiveSessionState> = sessionOrchestrator.sessionState

    private var allItems: List<NodeUiItem> = emptyList()
    private var refreshJob: Job? = null

    init {
        refresh()
    }

    /** Reloads nodes and their health badges. */
    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.update { current ->
                if (current is NodesUiState.Data) current.copy(refreshing = true, error = null)
                else NodesUiState.Loading
            }
            val result = nodeDiscovery.queryListedNodes(environment)
            val nodes = result.getOrNull()
            if (nodes == null) {
                _state.update { current ->
                    val message = result.exceptionOrNull()?.message ?: "Node query failed"
                    if (current is NodesUiState.Data) {
                        current.copy(refreshing = false, error = message)
                    } else {
                        NodesUiState.Data(
                            items = emptyList(),
                            query = "",
                            sort = SortBy.COUNTRY,
                            refreshing = false,
                            error = message,
                        )
                    }
                }
                return@launch
            }
            val health = nodeDiscovery.checkHealthBatch(nodes)
            allItems = nodes.map { node ->
                NodeUiItem(
                    pda = node.pda.toBase58(),
                    country = node.country,
                    uri = node.uri,
                    // Base units per GB -> whole tokens via the environment's
                    // mint decimals (6 on Devnet), never a hard-coded 1e8.
                    pricePerGbDvpn = node.channelPricePerGb.toDouble() /
                        environment.baseUnitsPerToken.toDouble(),
                    healthy = health[node.pda]?.let { it.status == "ok" },
                    wireguard = node.supportsWireguard(),
                    protocols = node.protocolNames(),
                    node = node,
                )
            }
            _state.update { current ->
                val (query, sort) = if (current is NodesUiState.Data) {
                    current.query to current.sort
                } else {
                    "" to SortBy.COUNTRY
                }
                NodesUiState.Data(
                    items = allItems,
                    query = query,
                    sort = sort,
                    refreshing = false,
                    error = null,
                )
            }
        }
    }

    /** Updates the search query (country or uri substring). */
    fun search(query: String) {
        _state.update { current ->
            if (current is NodesUiState.Data) current.copy(query = query)
            else current
        }
    }

    /** Changes the sort order. */
    fun sort(sortBy: SortBy) {
        _state.update { current ->
            if (current is NodesUiState.Data) current.copy(sort = sortBy)
            else current
        }
    }
}
