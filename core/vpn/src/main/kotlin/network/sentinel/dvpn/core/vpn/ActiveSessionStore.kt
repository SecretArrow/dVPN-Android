package network.sentinel.dvpn.core.vpn

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Session metadata persisted across process death so the app can detect that a dVPN
 * session was in flight when the process died. Deliberately does NOT contain the
 * WireGuard interface private key (or any key material): keys are memory-only, see
 * [WgTunnelConfig].
 *
 * ## Resume semantics
 *
 * On process death the OS kills the VPN service together with the process, so the
 * tunnel cannot be resumed in place. The app-layer orchestrator owns resume:
 *
 * 1. On next launch it reads [load] (or collects [active]) and, if a session is
 *    present, first closes or re-validates the on-chain node session (node sessions
 *    are keyed by the user credential, not by the WireGuard public key).
 * 2. It then generates a **new WireGuard keypair** and re-opens / re-binds the node
 *    session with the new public key.
 * 3. Only then does it call [VpnTunnel.start] with the fresh key material.
 *
 * `:core:vpn` intentionally exposes only the persistence primitive; the decision of
 * whether to resume, end or bill the persisted session belongs to the orchestrator.
 *
 * @param nodePda base58 PDA of the exit node the session was opened with.
 * @param sessionId base58 on-chain session identifier.
 * @param channelPda base58 PDA of the payment channel escrow.
 * @param startedAtMillis wall-clock start of the session.
 * @param peerPublicKey the node's WireGuard public key (public data, safe to persist).
 * @param endpointHost / [endpointPort] the node's WireGuard endpoint.
 * @param interfaceAddresses tunnel interface addresses (CIDR) handed out by the node.
 * @param mtu MTU applied to the tunnel interface.
 */
data class PersistedSession(
    val nodePda: String,
    val sessionId: String,
    val channelPda: String,
    val startedAtMillis: Long,
    val peerPublicKey: String,
    val endpointHost: String,
    val endpointPort: Int,
    val interfaceAddresses: List<String>,
    val mtu: Int,
)

private val Context.activeSessionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "dvpn_active_session",
)

/**
 * DataStore-backed store for the active session metadata. All writes are atomic;
 * [active] emits `null` after [clear] or when no session was ever persisted.
 */
@Singleton
class ActiveSessionStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val dataStore = context.activeSessionDataStore

    /** Hot flow of the persisted session, or `null` when none is active. */
    val active: Flow<PersistedSession?> = dataStore.data.map(::toSession)

    /** Persists [session], replacing any previous one. */
    suspend fun save(session: PersistedSession) {
        dataStore.edit { prefs ->
            prefs[KEY_NODE_PDA] = session.nodePda
            prefs[KEY_SESSION_ID] = session.sessionId
            prefs[KEY_CHANNEL_PDA] = session.channelPda
            prefs[KEY_STARTED_AT] = session.startedAtMillis
            prefs[KEY_PEER_PUBLIC_KEY] = session.peerPublicKey
            prefs[KEY_ENDPOINT_HOST] = session.endpointHost
            prefs[KEY_ENDPOINT_PORT] = session.endpointPort.toString()
            prefs[KEY_INTERFACE_ADDRESSES] = session.interfaceAddresses.joinToString(",")
            prefs[KEY_MTU] = session.mtu.toString()
        }
    }

    /** One-shot read of the persisted session, or `null`. */
    suspend fun load(): PersistedSession? = toSession(dataStore.data.first())

    /** Removes the persisted session (call when the session ends or is abandoned). */
    suspend fun clear() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_NODE_PDA)
            prefs.remove(KEY_SESSION_ID)
            prefs.remove(KEY_CHANNEL_PDA)
            prefs.remove(KEY_STARTED_AT)
            prefs.remove(KEY_PEER_PUBLIC_KEY)
            prefs.remove(KEY_ENDPOINT_HOST)
            prefs.remove(KEY_ENDPOINT_PORT)
            prefs.remove(KEY_INTERFACE_ADDRESSES)
            prefs.remove(KEY_MTU)
        }
    }

    private fun toSession(prefs: Preferences): PersistedSession? {
        val nodePda = prefs[KEY_NODE_PDA] ?: return null
        val sessionId = prefs[KEY_SESSION_ID] ?: return null
        val channelPda = prefs[KEY_CHANNEL_PDA] ?: return null
        val startedAt = prefs[KEY_STARTED_AT] ?: return null
        val peerPublicKey = prefs[KEY_PEER_PUBLIC_KEY] ?: return null
        val endpointHost = prefs[KEY_ENDPOINT_HOST] ?: return null
        val endpointPort = prefs[KEY_ENDPOINT_PORT]?.toIntOrNull() ?: return null
        val addresses = prefs[KEY_INTERFACE_ADDRESSES]
            ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
            ?: return null
        val mtu = prefs[KEY_MTU]?.toIntOrNull() ?: return null
        return PersistedSession(
            nodePda = nodePda,
            sessionId = sessionId,
            channelPda = channelPda,
            startedAtMillis = startedAt,
            peerPublicKey = peerPublicKey,
            endpointHost = endpointHost,
            endpointPort = endpointPort,
            interfaceAddresses = addresses,
            mtu = mtu,
        )
    }

    private companion object {
        val KEY_NODE_PDA = stringPreferencesKey("node_pda")
        val KEY_SESSION_ID = stringPreferencesKey("session_id")
        val KEY_CHANNEL_PDA = stringPreferencesKey("channel_pda")
        val KEY_STARTED_AT = longPreferencesKey("started_at_millis")
        val KEY_PEER_PUBLIC_KEY = stringPreferencesKey("peer_public_key")
        val KEY_ENDPOINT_HOST = stringPreferencesKey("endpoint_host")
        val KEY_ENDPOINT_PORT = stringPreferencesKey("endpoint_port")
        val KEY_INTERFACE_ADDRESSES = stringPreferencesKey("interface_addresses")
        val KEY_MTU = stringPreferencesKey("mtu")
    }
}
