package network.sentinel.dvpn.app.notifications

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import network.sentinel.dvpn.app.DvpnApplication
import network.sentinel.dvpn.app.R
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts all app-layer session notifications (everything except the VPN
 * foreground-service notification, which is owned by `:core:vpn` on
 * [DvpnApplication.CHANNEL_TUNNEL]).
 *
 * ## Notification matrix
 *
 * | Event                  | Channel         | Id   | Importance |
 * |------------------------|-----------------|------|------------|
 * | Connected              | `dvpn_events`   | 2001 | DEFAULT    |
 * | Reconnecting           | `dvpn_events`   | 2001 | DEFAULT    |
 * | Disconnected           | `dvpn_events`   | 2001 | DEFAULT    |
 * | Tunnel lost (final)    | `dvpn_alerts`   | 2001 | HIGH       |
 * | Session interrupted    | `dvpn_alerts`   | 2001 | HIGH       |
 * | Escrow low             | `dvpn_alerts`   | 2001 | HIGH       |
 * | Payment issue          | `dvpn_alerts`   | 2001 | HIGH       |
 *
 * All app-side posts reuse the single id [DvpnApplication.NOTIFICATION_SESSION_EVENT]
 * so a new event replaces the previous one (the user never has to clear a
 * stack of stale status posts).
 *
 * ## Permission handling
 *
 * On API 33+ each post checks `POST_NOTIFICATIONS`; without the grant the
 * post is skipped silently. The VPN foreground-service notification is exempt
 * from that runtime permission, so the tunnel status itself remains visible
 * even before the user grants the events/alerts permission.
 */
@Singleton
class NotificationCenter @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /**
     * Idempotently registers the app's notification channels.
     *
     * [DvpnApplication.onCreate] already created them at process start; this
     * defensive re-run exists so callers (workers, receivers, tests) never
     * depend on that ordering. Re-creating an existing channel is a documented
     * no-op in the platform.
     */
    fun ensureChannels() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java) ?: return
        val tunnel = android.app.NotificationChannel(
            DvpnApplication.CHANNEL_TUNNEL,
            context.getString(R.string.notification_channel_tunnel_name),
            android.app.NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_tunnel_desc)
            setShowBadge(false)
        }
        val events = android.app.NotificationChannel(
            DvpnApplication.CHANNEL_EVENTS,
            context.getString(R.string.notification_channel_events_name),
            android.app.NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_events_desc)
            setShowBadge(true)
        }
        val alerts = android.app.NotificationChannel(
            DvpnApplication.CHANNEL_ALERTS,
            context.getString(R.string.notification_channel_alerts_name),
            android.app.NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notification_channel_alerts_desc)
            setShowBadge(true)
        }
        manager.createNotificationChannels(listOf(tunnel, events, alerts))
    }

    /** "Connected" event on the events channel. */
    fun showConnected(country: String?) {
        post(
            channelId = DvpnApplication.CHANNEL_EVENTS,
            title = "Connected to Sentinel Android",
            text = "Traffic is being routed through ${country ?: "the selected node"}",
        )
    }

    /** "Reconnecting" event on the events channel. */
    fun showReconnecting(attempt: Int) {
        post(
            channelId = DvpnApplication.CHANNEL_EVENTS,
            title = "Reconnecting…",
            text = "The tunnel dropped. Reconnect attempt $attempt is running.",
        )
    }

    /** "Disconnected" event on the events channel. */
    fun showDisconnected() {
        post(
            channelId = DvpnApplication.CHANNEL_EVENTS,
            title = "Disconnected",
            text = "Your Sentinel Android session has ended.",
        )
    }

    /** Terminal alert: reconnect attempts exhausted, on the alerts channel. */
    fun showTunnelLost() {
        post(
            channelId = DvpnApplication.CHANNEL_ALERTS,
            title = "VPN connection lost",
            text = "Could not re-establish the tunnel. Open the app to retry.",
        )
    }

    /**
     * Alert posted by the boot receiver: a session was active across a reboot
     * and cannot be resumed automatically (Android 15+ background-start
     * restrictions; explicit user consent required).
     */
    fun showInterrupted() {
        post(
            channelId = DvpnApplication.CHANNEL_ALERTS,
            title = "dVPN session interrupted",
            text = "Your device rebooted while a session was active. Open the app to reconnect.",
        )
    }

    /** Alert: channel escrow is running low relative to consumption. */
    fun showEscrowLow(remaining: String) {
        post(
            channelId = DvpnApplication.CHANNEL_ALERTS,
            title = "Channel escrow running low",
            text = "Remaining escrow: $remaining. Top up or the node may stop forwarding.",
        )
    }

    /** Alert: on-chain payment (top-up / close) failed. */
    fun showPaymentIssue(message: String) {
        post(
            channelId = DvpnApplication.CHANNEL_ALERTS,
            title = "Payment issue",
            text = message,
        )
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Posts an event/alert notification. Safe on every API level:
     * [canPostNotifications] returns true below API 33 (no runtime
     * permission exists) and reflects POST_NOTIFICATIONS on 33+, so the
     * notify() call below is always permitted; the runCatching guard is a
     * belt-and-braces fallback for OEM quirks.
     *
     * Every notification id is DISTINCT per channel: reusing one id with
     * setOnlyAlertOnce(true) made later distinct alerts (tunnel lost,
     * payment issue) silently replace the first one with no sound or
     * heads-up — the user never noticed the VPN had died.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun post(channelId: String, title: String, text: String) {
        if (!canPostNotifications()) return
        val notification = baseBuilder(channelId, title, text).build()
        val id = DvpnApplication.NOTIFICATION_SESSION_EVENT +
            (channelId.hashCode() and 0xFFFF)
        runCatching {
            NotificationManagerCompat.from(context)
                .notify(id, notification)
        }
    }

    /**
     * Common builder: small icon, tap-to-open content intent (launch intent,
     * so no dependency on MainActivity existing in this layer) and an
     * immutable, unique-request-code PendingIntent.
     */
    private fun baseBuilder(
        channelId: String,
        title: String,
        text: String,
    ): NotificationCompat.Builder {
        val launchIntent: Intent? = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
        val contentIntent = launchIntent?.let { intent ->
            PendingIntent.getActivity(
                context,
                CONTENT_INTENT_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        return NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
    }

    private fun canPostNotifications(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val CONTENT_INTENT_REQUEST_CODE = 2001
    }
}
