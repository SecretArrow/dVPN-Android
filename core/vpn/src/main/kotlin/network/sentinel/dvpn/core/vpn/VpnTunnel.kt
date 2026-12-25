package network.sentinel.dvpn.core.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** Lifecycle states exposed to the app layer. */
enum class TunnelState {
    /** No tunnel exists. */
    DISCONNECTED,

    /** The service is starting and WireGuard configuration is being applied. */
    CONNECTING,

    /** WireGuard reports the tunnel UP and traffic is flowing (or ready to). */
    CONNECTED,

    /** The tunnel is being torn down. */
    DISCONNECTING,

    /** The tunnel failed: see [VpnTunnel.lastError]. */
    ERROR,
}

/**
 * Live traffic counters for the active tunnel.
 *
 * @param rxBytes cumulative bytes received through the tunnel.
 * @param txBytes cumulative bytes sent through the tunnel.
 * @param startedAtMillis wall-clock millis (from [System.currentTimeMillis]) at the
 *   moment the tunnel reached [TunnelState.CONNECTED].
 */
data class TunnelStats(
    val rxBytes: Long,
    val txBytes: Long,
    val startedAtMillis: Long,
) {
    /** Whole seconds the tunnel has been up, derived from the current wall clock. */
    val durationSeconds: Long
        get() = (System.currentTimeMillis() - startedAtMillis) / 1000
}

/**
 * Immutable description of a single-peer WireGuard tunnel.
 *
 * The interface private key is held in memory ONLY; [VpnTunnel] never persists it and
 * it must not be written to logs, DataStore or disk by any caller.
 *
 * @param interfacePrivateKeyBase64 base64 X25519 private key of the local interface.
 * @param interfaceAddresses CIDR addresses to assign inside the tunnel, e.g. `10.8.0.2/32`.
 * @param dnsServers DNS resolvers handed to the tunnel interface.
 * @param mtu interface MTU; coerced to at least 1280 when applied.
 * @param peerPublicKeyBase64 base64 X25519 public key of the exit node peer.
 * @param endpointHost exit node host (IP or domain).
 * @param endpointPort exit node UDP port.
 * @param allowedIps routes pushed into the tunnel; defaults to full-tunnel IPv4 + IPv6.
 * @param persistentKeepaliveSeconds WireGuard keepalive; 25 is the standard value for
 *   NAT traversal.
 */
data class WgTunnelConfig(
    val interfacePrivateKeyBase64: String,
    val interfaceAddresses: List<String>,
    val dnsServers: List<String>,
    val mtu: Int,
    val peerPublicKeyBase64: String,
    val endpointHost: String,
    val endpointPort: Int,
    val allowedIps: List<String> = DEFAULT_ALLOWED_IPS,
    val persistentKeepaliveSeconds: Int = DEFAULT_KEEPALIVE_SECONDS,
) {
    companion object {
        val DEFAULT_ALLOWED_IPS: List<String> = listOf("0.0.0.0/0", "::/0")
        const val DEFAULT_KEEPALIVE_SECONDS: Int = 25
    }
}

/**
 * Public entry point of `:core:vpn`: bring a WireGuard tunnel up/down, observe state
 * and traffic statistics, verify real egress through the tunnel.
 *
 * Design notes:
 * - The userspace backend ([GoBackend]) is created lazily around the live
 *   [DvpnVpnService] instance; if the service is restarted (process death, revocation)
 *   a new backend is bound automatically on the next [start].
 * - A DEFAULT-network callback (one network at a time) drives both the
 *   kill-switch and Wi-Fi/cellular roaming: when the default route moves to a
 *   different physical network while CONNECTED, the tunnel is re-established so
 *   `establish()` + `protect()` re-bind wg-go's UDP socket to the new network —
 *   without this the handshake silently dies after the switch. Only when no
 *   usable network remains is the tunnel dropped to ERROR (kill-switch) so no
 *   packet can leak outside the tunnel routes. The earlier broad
 *   `registerNetworkCallback` killed the tunnel whenever ANY network (e.g.
 *   Wi-Fi) was lost, even though cellular kept routing — that made the VPN
 *   unusable on Wi-Fi handoffs.
 * - The WireGuard interface private key never leaves this class's memory.
 */
@Singleton
class VpnTunnel @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(TunnelState.DISCONNECTED)
    val state: StateFlow<TunnelState> = _state.asStateFlow()

    private val _stats = MutableStateFlow<TunnelStats?>(null)
    val stats: StateFlow<TunnelStats?> = _stats.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    // Cross-thread state: written on Dispatchers.Default, read from WireGuard backend
    // callback threads and the service's main thread; volatile for visibility.
    @Volatile private var currentTunnel: Tunnel? = null
    @Volatile private var currentBackend: GoBackend? = null
    @Volatile private var backendService: DvpnVpnService? = null
    @Volatile private var startedAtMillis: Long = 0L
    @Volatile private var statsJob: Job? = null
    @Volatile private var rebindJob: Job? = null
    private val activeConfigRef = AtomicReference<WgTunnelConfig?>(null)
    @Volatile private var networkCallbackRegistered = false

    /**
     * Decides what to do when the default network changes; see
     * [NetworkEventDecision]. `null` until the callback first fires.
     */
    private val networkTracker = DefaultNetworkTracker(
        isSameNetwork = { a, b -> a == b },
        hasUsableDefault = { activeNetworkHasInternet() },
    )

    /**
     * Default-network callback (one network at a time, the one the system
     * routes through). Replaces the earlier broad `registerNetworkCallback`
     * approach, which fired `onLost` for EVERY qualifying network: losing
     * Wi-Fi while cellular kept running killed a perfectly healthy tunnel.
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val decision = networkTracker.onDefaultAvailable(
                network,
                tunnelUp = _state.value == TunnelState.CONNECTED,
            )
            when (decision) {
                NetworkEventDecision.NONE -> Unit
                NetworkEventDecision.REBIND -> rebindTunnel("default network changed")
                NetworkEventDecision.FAIL -> killTunnel("underlying network lost")
            }
        }

        override fun onLost(network: Network) {
            when (networkTracker.onDefaultLost(network)) {
                NetworkEventDecision.FAIL -> killTunnel("underlying network lost")
                else -> Unit
            }
        }
    }

    /** True when the system's active network still has internet. */
    private fun activeNetworkHasInternet(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * Kill-switch: drop the tunnel to ERROR and set WireGuard DOWN so no
     * packet can leak outside the tunnel routes.
     */
    private fun killTunnel(reason: String) {
        if (_state.value != TunnelState.CONNECTED) return
        Timber.w("Killing tunnel: %s", reason)
        _lastError.value = reason
        _state.value = TunnelState.ERROR
        _stats.value = null
        val backend = currentBackend
        val tunnel = currentTunnel
        if (backend != null && tunnel != null) {
            scope.launch {
                runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }
            }
        }
    }

    /**
     * Re-establishes the tunnel because the system moved the default route
     * to a different physical network (Wi-Fi <-> cellular). The wg-go UDP
     * socket was protected against the OLD network's interface; without a
     * restart the handshake keeps going out the dead interface and the
     * tunnel silently stops carrying traffic.
     *
     * Serialized through [rebindJob] so overlapping network events during a
     * rapid Wi-Fi/cellular flap produce at most one restart at a time; the
     * still-active config is re-applied, so the WireGuard peer is unchanged.
     */
    private fun rebindTunnel(reason: String) {
        if (_state.value != TunnelState.CONNECTED) return
        if (rebindJob?.isActive == true) {
            Timber.d("Rebind already in progress (%s) — ignoring '%s'", reason, reason)
            return
        }
        val config = activeConfigRef.get() ?: return
        rebindJob = scope.launch {
            Timber.i("Rebinding tunnel: %s", reason)
            runCatching {
                val backend = currentBackend
                val tunnel = currentTunnel
                if (backend != null && tunnel != null) {
                    backend.setState(tunnel, Tunnel.State.DOWN, null)
                }
                val service = ensureServiceStarted()
                val activeBackend = obtainBackend(service)
                val wgTunnel = buildTunnel()
                activeBackend.setState(wgTunnel, Tunnel.State.UP, buildWgConfig(config))
                currentTunnel = wgTunnel
            }.onFailure { t ->
                Timber.e(t, "Tunnel rebind failed after network change")
                killTunnel("rebind failed: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    init {
        VpnTunnelRegistry.setRevokedListener {
            _lastError.value = "VPN permission revoked"
            _state.value = TunnelState.ERROR
            _stats.value = null
        }
    }

    /** Intent to show the system VPN consent dialog, or `null` when already granted. */
    fun vpnPermissionIntent(ctx: Context): Intent? = VpnServicePreparedChecker.prepareIntent(ctx)

    /** `true` when the user already granted VPN permission for this app. */
    fun isVpnPrepared(ctx: Context): Boolean = VpnServicePreparedChecker.isPrepared(ctx)

    /**
     * Brings the tunnel UP with the given configuration.
     *
     * Starts (or reuses) the hosting foreground service, binds a [GoBackend] to it,
     * applies the WireGuard config and waits for the backend to report UP.
     *
     * @return [Result.success] once WireGuard is UP, or [Result.failure] with the
     *   reason (service timeout, parse error, backend error). On failure the state
     *   becomes [TunnelState.ERROR] with [lastError] set.
     */
    suspend fun start(config: WgTunnelConfig): Result<Unit> = withContext(Dispatchers.Default) {
        _state.value = TunnelState.CONNECTING
        _lastError.value = null
        try {
            val service = ensureServiceStarted()
            val backend = obtainBackend(service)
            val wgTunnel = buildTunnel()
            val wgConfig = buildWgConfig(config)

            val previousTunnel = currentTunnel
            if (previousTunnel != null && previousTunnel !== wgTunnel) {
                runCatching { backend.setState(previousTunnel, Tunnel.State.DOWN, null) }
            }

            backend.setState(wgTunnel, Tunnel.State.UP, wgConfig)
            currentTunnel = wgTunnel
            activeConfigRef.set(config)
            registerNetworkCallbackOnce()
            Result.success(Unit)
        } catch (t: Throwable) {
            Timber.e(t, "Failed to start tunnel")
            _lastError.value = t.message ?: t.javaClass.simpleName
            _state.value = TunnelState.ERROR
            _stats.value = null
            Result.failure(t)
        }
    }

    /**
     * Tears the tunnel down and stops the hosting foreground service.
     *
     * Always returns success unless the service stop intent itself fails to dispatch;
     * a backend failure while going DOWN is logged but not propagated because the
     * desired end state (nothing running) is still reached.
     */
    suspend fun stop(): Result<Unit> = withContext(Dispatchers.Default) {
        _state.value = TunnelState.DISCONNECTING
        statsJob?.cancel()
        statsJob = null
        rebindJob?.cancel()
        rebindJob = null
        unregisterNetworkCallback()
        val backend = currentBackend
        val tunnel = currentTunnel
        if (backend != null && tunnel != null) {
            runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }
                .onFailure { Timber.w(it, "Backend reported error while stopping tunnel") }
        }
        currentTunnel = null
        activeConfigRef.set(null)
        _stats.value = null
        _state.value = TunnelState.DISCONNECTED
        runCatching {
            // Only dispatch when the service is actually alive: a background
            // startService() call would throw IllegalStateException on API 26+.
            if (VpnTunnelRegistry.service != null) {
                // The service is in the foreground already; a plain startService
                // delivers the stop intent without re-arming the
                // startForegroundService() obligation.
                context.startService(
                    Intent(context, DvpnVpnService::class.java)
                        .setAction(DvpnVpnService.ACTION_STOP),
                )
            }
        }.onFailure {
            Timber.w(it, "Failed to dispatch stop intent to VPN service")
        }
        Result.success(Unit)
    }

    /** Convenience: stop then start with the same config. */
    suspend fun restart(config: WgTunnelConfig): Result<Unit> {
        val stopped = stop()
        return stopped.fold(
            onSuccess = { start(config) },
            onFailure = { Result.failure(it) },
        )
    }

    /**
     * Verifies that traffic actually leaves through the tunnel: performs an HTTPS
     * request to Cloudflare's trace endpoint and checks for a well-formed body.
     *
     * @return `true` only when the tunnel is CONNECTED and the request succeeds.
     */
    suspend fun verifyTunnelConnectivity(timeoutMs: Long = 8000): Boolean =
        withContext(Dispatchers.Default) {
            if (_state.value != TunnelState.CONNECTED) return@withContext false
            val egress = egressIp(timeoutMs)
            egress != null
        }

    /**
     * Queries Cloudflare's trace endpoint through the tunnel and extracts the egress
     * IP seen by the outside world.
     *
     * @return the egress IP, or `null` on any failure (offline, timeout, parse).
     */
    suspend fun egressIp(timeoutMs: Long = 6000): String? = withContext(Dispatchers.Default) {
        runCatching {
            val request = Request.Builder()
                .url(TRACE_URL)
                .get()
                .build()
            val response = httpClient
                .newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
                .newCall(request)
                .execute()
            response.use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string() ?: return@runCatching null
                if (!body.contains("ip=")) return@runCatching null
                IP_REGEX.find(body)?.groupValues?.get(1)
            }
        }.getOrNull()
    }

    /** Snapshot of the config currently applied, or `null` when no tunnel is up. */
    fun currentConfig(): WgTunnelConfig? = activeConfigRef.get()

    private suspend fun ensureServiceStarted(): DvpnVpnService {
        val existing = VpnTunnelRegistry.service
        if (existing != null) return existing
        runCatching {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DvpnVpnService::class.java)
                    .setAction(DvpnVpnService.ACTION_START),
            )
        }.getOrElse { t ->
            throw IllegalStateException("Unable to start VPN service: ${t.message}", t)
        }
        val started = withTimeoutOrNull(SERVICE_START_TIMEOUT_MILLIS) {
            var svc: DvpnVpnService?
            while (true) {
                svc = VpnTunnelRegistry.service
                if (svc != null) break
                delay(SERVICE_POLL_INTERVAL_MILLIS)
            }
            svc!!
        }
        return started ?: throw IllegalStateException("VPN service did not start")
    }

    private fun obtainBackend(service: DvpnVpnService): GoBackend {
        val cachedBackend = currentBackend
        if (cachedBackend != null && backendService === service) return cachedBackend
        val backend = GoBackend(service)
        currentBackend = backend
        backendService = service
        return backend
    }

    private fun buildTunnel(): Tunnel = object : Tunnel {
        override fun getName(): String = TUNNEL_NAME

        override fun onStateChange(newState: Tunnel.State) {
            Timber.i("WireGuard tunnel state -> %s", newState)
            when (newState) {
                Tunnel.State.UP -> {
                    startedAtMillis = System.currentTimeMillis()
                    _state.value = TunnelState.CONNECTED
                    startStatsPolling()
                }
                Tunnel.State.DOWN -> {
                    // A rebind intentionally bounces the backend DOWN before
                    // going UP again; only surface a real disconnect.
                    if (_state.value == TunnelState.CONNECTED && rebindJob?.isActive != true) {
                        statsJob?.cancel()
                        statsJob = null
                        _stats.value = null
                        _state.value = TunnelState.DISCONNECTED
                    }
                }
                Tunnel.State.TOGGLE -> Unit // never delivered by GoBackend; no-op
            }
        }
    }

    private fun buildWgConfig(config: WgTunnelConfig): Config {
        val wgInterface = Interface.Builder()
            .parsePrivateKey(config.interfacePrivateKeyBase64)
            .parseAddresses(config.interfaceAddresses.joinToString(","))
            .parseDnsServers(config.dnsServers.joinToString(","))
            .parseMtu(config.mtu.coerceIn(1280, 65535).toString())
            .build()
        val peer = Peer.Builder()
            .parsePublicKey(config.peerPublicKeyBase64)
            .parseEndpoint("${config.endpointHost}:${config.endpointPort}")
            .parseAllowedIPs(config.allowedIps.joinToString(","))
            .parsePersistentKeepalive(config.persistentKeepaliveSeconds.toString())
            .build()
        return Config.Builder()
            .setInterface(wgInterface)
            .addPeer(peer)
            .build()
    }

    private fun startStatsPolling() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (_state.value == TunnelState.CONNECTED) {
                val backend = currentBackend
                val tunnel = currentTunnel
                if (backend != null && tunnel != null) {
                    val snapshot = runCatching { backend.getStatistics(tunnel) }.getOrNull()
                    if (snapshot != null) {
                        val rx = snapshot.totalRx()
                        val tx = snapshot.totalTx()
                        _stats.value = TunnelStats(
                            rxBytes = rx,
                            txBytes = tx,
                            startedAtMillis = startedAtMillis,
                        )
                    }
                }
                delay(STATS_POLL_INTERVAL_MILLIS)
            }
        }
    }

    private fun registerNetworkCallbackOnce() {
        if (networkCallbackRegistered) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.registerDefaultNetworkCallback(networkCallback) }
            .onSuccess {
                networkCallbackRegistered = true
                Timber.i("Default-network callback registered")
            }
            .onFailure { Timber.w(it, "Could not register network callback") }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
        networkTracker.reset()
    }

    private companion object {
        const val TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"
        const val TUNNEL_NAME = "sentinel"
        const val SERVICE_START_TIMEOUT_MILLIS = 10_000L
        const val SERVICE_POLL_INTERVAL_MILLIS = 100L
        const val STATS_POLL_INTERVAL_MILLIS = 2_000L
        val IP_REGEX = Regex("""ip=([0-9a-fA-F:.]+)""")
    }
}
