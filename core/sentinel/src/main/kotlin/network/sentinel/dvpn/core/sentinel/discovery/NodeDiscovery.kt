package network.sentinel.dvpn.core.sentinel.discovery

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.model.HealthResponse
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.sentinel.nodeapi.NodeApiClient
import network.sentinel.dvpn.core.sentinel.program.SentinelProgramClient
import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * Combines on-chain node discovery with node API health probing.
 */
class NodeDiscovery(
    private val program: SentinelProgramClient,
    private val nodeApi: NodeApiClient,
) {

    /**
     * Lists usable nodes: on-chain status LISTED (1), an `https://` URI that
     * is neither a `.invalid` placeholder nor a loopback address, and
     * WireGuard support.
     */
    suspend fun queryListedNodes(env: SentinelEnvironment): Result<List<NodeInfo>> =
        program.queryNodes(env).mapCatching { nodes ->
            nodes.filter { node ->
                node.status == NodeInfo.STATUS_LISTED &&
                    node.uri.startsWith("https://") &&
                    !node.uri.contains(".invalid") &&
                    !node.uri.contains("127.0.0.1") &&
                    node.supportsWireguard()
            }
        }

    /**
     * Probes one node's `/v1/health` endpoint with a per-node timeout of
     * [timeoutMs] milliseconds. Returns null on any failure (offline node,
     * TLS issue, timeout); health probing must never throw.
     */
    suspend fun checkHealth(node: NodeInfo, timeoutMs: Long = 5000): HealthResponse? {
        val scheme = when {
            node.uri.startsWith("https://", ignoreCase = true) -> "https"
            node.uri.startsWith("http://", ignoreCase = true) -> "http"
            else -> return null
        }
        return runCatching {
            nodeApi.healthWithTimeout(node.uri, scheme, timeoutMs).getOrThrow()
        }.getOrNull()
    }

    /**
     * Probes the health of many nodes concurrently. Missing keys map to null;
     * failures never abort the batch.
     */
    suspend fun checkHealthBatch(nodes: List<NodeInfo>): Map<Pubkey, HealthResponse?> =
        coroutineScope {
            nodes.map { node ->
                async { node.pda to checkHealth(node) }
            }.awaitAll().toMap()
        }
}
