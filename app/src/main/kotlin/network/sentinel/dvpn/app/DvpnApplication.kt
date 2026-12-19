package network.sentinel.dvpn.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application entry point.
 *
 * Creates the app's notification channels at process start so that every
 * notification posted later (tunnel status, session events, reconnect
 * attempts) always lands on a pre-registered channel:
 *
 *  - `dvpn_tunnel`  — ongoing VPN foreground-service notification
 *  - `dvpn_events`  — session lifecycle events (connected, closed, errors)
 *  - `dvpn_status`  — high-importance transient alerts (payment failed,
 *    escrow exhausted, tunnel died) that must break through Do Not Disturb
 *    when the user has allowed it
 *
 * WorkManager is initialized on demand with a Hilt-aware worker factory
 * (the default initializer is removed in the manifest), so keepalive and
 * reconnect workers can receive `@HiltWorker` dependencies.
 */
@HiltAndroidApp
class DvpnApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) Log.DEBUG else Log.ERROR)
            .build()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Ongoing tunnel state; the VPN service owns its lifecycle.
        val tunnel = NotificationChannel(
            CHANNEL_TUNNEL,
            getString(R.string.notification_channel_tunnel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_tunnel_desc)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }

        // Session lifecycle events the user may care about when the app is
        // in the background: connected, reconnecting, closed by the node.
        val events = NotificationChannel(
            CHANNEL_EVENTS,
            getString(R.string.notification_channel_events_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = getString(R.string.notification_channel_events_desc)
            setShowBadge(true)
        }

        // High-importance alerts: escrow exhausted, payment failure,
        // tunnel lost and not recovering.
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            getString(R.string.notification_channel_alerts_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = getString(R.string.notification_channel_alerts_desc)
            setShowBadge(true)
        }

        manager.createNotificationChannels(listOf(tunnel, events, alerts))
    }

    companion object {
        const val CHANNEL_TUNNEL = "dvpn_tunnel"
        const val CHANNEL_EVENTS = "dvpn_events"
        const val CHANNEL_ALERTS = "dvpn_alerts"

        /**
         * Notification ids used across the app; centralised so the VPN
         * service (1001, owned by :core:vpn) never collides with app-side
         * notifications.
         */
        const val NOTIFICATION_TUNNEL = 1001
        const val NOTIFICATION_SESSION_EVENT = 2001
        private const val NOTIFICATION_ALERT = 2002
    }
}
