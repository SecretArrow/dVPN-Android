package network.sentinel.dvpn.core.vpn

/**
 * Pure decision logic for reacting to underlying-network changes while a
 * VPN tunnel is up. Extracted from the Android callback so it can be unit
 * tested without a device.
 *
 * Three situations must be distinguished:
 *
 * 1. [Decision.NONE] — nothing to do. Either no tunnel is up, or the event
 *    is redundant (the new default is the same network we already use, or
 *    it is the VPN's own network). This is by far the most common case:
 *    `onAvailable`/`onCapabilitiesChanged` fire frequently.
 *
 * 2. [Decision.REBIND] — the system switched the default route to a
 *    DIFFERENT physical network while the tunnel is CONNECTED (e.g. the
 *    phone moved from cellular to Wi-Fi). The wg-go UDP socket was
 *    `protect()`ed against the OLD network's interface; after the switch it
 *    keeps sending out the old interface (or into a black hole when the old
 *    network is gone). The handshake dies silently while the tunnel stays
 *    "CONNECTED" — the user sees a connected VPN with zero traffic. The fix
 *    is to tear down and re-establish the tunnel so `establish()` +
 *    `protect()` re-bind to the NEW default network.
 *
 * 3. [Decision.FAIL] — the old default network is gone AND no usable
 *    replacement exists (offline). Kill-switch semantics: drop the tunnel
 *    to ERROR so no packet leaks outside the tunnel routes.
 */
enum class NetworkEventDecision {
    /** Nothing to do — stay on the current network. */
    NONE,

    /**
     * Default network changed to a different physical network while
     * CONNECTED — re-establish the tunnel to re-bind wg-go's socket.
     */
    REBIND,

    /** No usable underlying network anymore — kill-switch the tunnel. */
    FAIL,
}

/**
 * Stateful tracker fed by [android.net.ConnectivityManager.NetworkCallback]
 * events. Callers translate Android callbacks into [onDefaultAvailable] /
 * [onLost] and act on the returned [NetworkEventDecision].
 *
 * @param isSameNetwork compares two networks for identity; in production
 *   this is `Network == Network` (handle comparison). Injected for tests.
 * @param hasUsableDefault invoked when the previous default is lost to
 *   check whether ANY other network with internet still exists; in
 *   production this reads `ConnectivityManager.activeNetwork` +
 *   capabilities. Injected for tests.
 */
class DefaultNetworkTracker(
    private val isSameNetwork: (Any?, Any?) -> Boolean,
    private val hasUsableDefault: () -> Boolean,
) {
    /** The network the current tunnel's socket is bound to, or null. */
    private var boundNetwork: Any? = null

    /** A default network exists right now (seen available, not yet lost). */
    private var defaultAvailable: Boolean = false

    /**
     * `onAvailable(network)` of the DEFAULT network callback.
     *
     * Registering a default-network callback immediately delivers the
     * current default, which seeds [boundNetwork] without triggering a
     * rebind (same network → [NetworkEventDecision.NONE]).
     */
    fun onDefaultAvailable(network: Any?, tunnelUp: Boolean): NetworkEventDecision {
        val wasAvailable = defaultAvailable
        defaultAvailable = true

        if (boundNetwork == null) {
            // First sighting (callback registration or tunnel just came up
            // on this network): bind, no action needed.
            boundNetwork = network
            return NetworkEventDecision.NONE
        }

        val changedToDifferent = !isSameNetwork(boundNetwork, network)
        if (!wasAvailable) {
            // We were offline (or thought so) and a default came back.
            boundNetwork = network
            return if (tunnelUp) NetworkEventDecision.REBIND else NetworkEventDecision.NONE
        }

        if (changedToDifferent) {
            // Roaming between physical networks (cellular <-> wifi).
            boundNetwork = network
            return if (tunnelUp) NetworkEventDecision.REBIND else NetworkEventDecision.NONE
        }
        return NetworkEventDecision.NONE
    }

    /**
     * `onLost(network)` — for a default-network callback this means the
     * current default route disappeared.
     *
     * Returns [NetworkEventDecision.FAIL] only when no replacement default
     * network exists; otherwise the system is mid-switch and an
     * `onAvailable` for the replacement follows immediately, so no action
     * is taken here ([NetworkEventDecision.NONE]).
     */
    fun onDefaultLost(network: Any?): NetworkEventDecision {
        if (boundNetwork != null && !isSameNetwork(boundNetwork, network)) {
            // A non-default network was lost (stale event) — irrelevant.
            return NetworkEventDecision.NONE
        }
        if (!hasUsableDefault()) {
            defaultAvailable = false
            return NetworkEventDecision.FAIL
        }
        // The system still has a usable default (e.g. cellular took over
        // the moment Wi-Fi dropped). Keep the tunnel; the socket rebind
        // happens when onAvailable delivers the new default.
        return NetworkEventDecision.NONE
    }

    /** Forget the bound network (tunnel stopped — start fresh next time). */
    fun reset() {
        boundNetwork = null
        defaultAvailable = false
    }
}
