package network.sentinel.dvpn.core.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.wireguard.android.backend.GoBackend
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber

/**
 * Foreground [android.net.VpnService] hosting the userspace WireGuard Go backend.
 *
 * The service owns no tunnel state itself: [VpnTunnel] (the module's public API) drives
 * the backend while this service merely keeps the process alive, displays the ongoing
 * notification and reacts to system revocation (user disabled the VPN, another VPN
 * app took over, always-on switch-off, etc.).
 *
 * Manifest requirements are documented in `docs/agents/05-vpn-notes.md`; the `:app`
 * module must declare this service with `android:foregroundServiceType="specialUse"`,
 * `android.permission.BIND_VPN_SERVICE`, `exported="true"` and an intent-filter for
 * `android.net.VpnService`.
 */
@AndroidEntryPoint
class DvpnVpnService : GoBackend.VpnService() {

    companion object {
        /** Start (or ensure started) the hosting foreground service. */
        const val ACTION_START = "network.sentinel.dvpn.vpn.START"

        /** Stop the hosting foreground service. */
        const val ACTION_STOP = "network.sentinel.dvpn.vpn.STOP"

        private const val NOTIFICATION_CHANNEL_ID = "dvpn_tunnel"
        private const val NOTIFICATION_CHANNEL_NAME = "VPN Connection"
        private const val NOTIFICATION_ID = 1001
    }

    override fun onCreate() {
        super.onCreate()
        VpnTunnelRegistry.attach(this)
        Timber.d("DvpnVpnService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startForegroundInternal()
            ACTION_STOP -> {
                // Satisfy any pending startForegroundService() obligation before
                // dropping out of the foreground state.
                startForegroundInternal()
                VpnTunnelRegistry.detach(this)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                Timber.d("DvpnVpnService stopped via ACTION_STOP")
            }
            else -> {
                // Re-delivered or null intent (system restart): keep the notification
                // up; the tunnel itself is driven from VpnTunnel / app orchestrator.
                startForegroundInternal()
            }
        }
        return START_STICKY
    }

    /**
     * Called by the system when a competing VPN is prepared or this VPN is revoked.
     * The tunnel must be torn down without going through the normal stop path.
     */
    override fun onRevoke() {
        super.onRevoke()
        Timber.w("VPN revoked by system or user")
        VpnTunnelRegistry.notifyRevoked()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        VpnTunnelRegistry.detach(this)
        Timber.d("DvpnVpnService destroyed")
        super.onDestroy()
    }

    private fun startForegroundInternal() {
        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            foregroundServiceType(),
        )
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            NOTIFICATION_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Ongoing status of the dVPN WireGuard tunnel"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Decentralized VPN")
            .setContentText("VPN tunnel active — tap to open")
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
}
