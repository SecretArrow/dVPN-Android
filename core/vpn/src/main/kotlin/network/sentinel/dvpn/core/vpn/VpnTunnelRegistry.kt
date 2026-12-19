package network.sentinel.dvpn.core.vpn

import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide bridge between [DvpnVpnService] and the [VpnTunnel] singleton.
 *
 * The WireGuard backend is constructed around a live service instance, and the tunnel
 * must be able to reach that instance (and observe system revocation) without a
 * broadcast or binder round-trip. This registry is the simplest thread-safe holder:
 * the service attaches in [android.app.Service.onCreate] and detaches in
 * [android.app.Service.onDestroy], both on the main thread, while readers on other
 * dispatchers see the [AtomicReference] safely.
 */
internal object VpnTunnelRegistry {

    private val serviceRef = AtomicReference<DvpnVpnService?>(null)
    private val revokedListener = AtomicReference<(() -> Unit)?>(null)

    /** Currently attached service instance, or `null` while the service is down. */
    val service: DvpnVpnService?
        get() = serviceRef.get()

    /**
     * Registers the revocation handler owned by the [VpnTunnel] singleton.
     * The listener is invoked on the main thread from [DvpnVpnService.onRevoke].
     */
    fun setRevokedListener(listener: (() -> Unit)?) {
        revokedListener.set(listener)
    }

    /** Called from [DvpnVpnService.onCreate]. */
    fun attach(service: DvpnVpnService) {
        serviceRef.set(service)
    }

    /** Called from [DvpnVpnService.onDestroy] and on ACTION_STOP; clears only if the live service still matches. */
    fun detach(service: DvpnVpnService) {
        serviceRef.compareAndSet(service, null)
    }

    /** Called from [DvpnVpnService.onRevoke]; forwards to the tunnel if present. */
    fun notifyRevoked() {
        revokedListener.get()?.invoke()
    }
}
