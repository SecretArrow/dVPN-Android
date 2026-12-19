package network.sentinel.dvpn.core.vpn

import android.content.Context
import android.content.Intent

/**
 * Stable, side-effect free helpers around [android.net.VpnService.prepare].
 *
 * Kept as an object (rather than only methods on [VpnTunnel]) so UI layers can check
 * VPN readiness without obtaining the tunnel singleton; delegates to the identical
 * logic on [VpnTunnel] so there is exactly one source of truth.
 */
object VpnPermissionHelper {

    /** `true` when the user already granted VPN permission for this app. */
    fun isVpnPrepared(context: Context): Boolean =
        VpnServicePreparedChecker.isPrepared(context)

    /**
     * Intent to launch the system VPN consent dialog, or `null` when permission is
     * already granted (start it with `startActivityForResult` / the Activity Result API).
     */
    fun vpnPermissionIntent(context: Context): Intent? =
        VpnServicePreparedChecker.prepareIntent(context)
}

/** Internal indirection so the helper and [VpnTunnel] share one implementation. */
internal object VpnServicePreparedChecker {
    fun prepareIntent(context: Context): Intent? = android.net.VpnService.prepare(context)
    fun isPrepared(context: Context): Boolean = android.net.VpnService.prepare(context) == null
}
