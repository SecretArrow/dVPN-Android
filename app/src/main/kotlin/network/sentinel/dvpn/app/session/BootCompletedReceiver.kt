package network.sentinel.dvpn.app.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.runBlocking
import network.sentinel.dvpn.app.notifications.NotificationCenter
import network.sentinel.dvpn.core.vpn.ActiveSessionStore
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/**
 * BOOT_COMPLETED receiver: detects that a dVPN session was active across a
 * reboot.
 *
 * ## Design decision: no auto-start after boot
 *
 * The VPN is deliberately NOT restarted automatically:
 *
 * - Android 15+ heavily restricts starting foreground services from the
 *   BOOT_COMPLETED broadcast (only a few FGS types qualify, and VPN is not
 *   exempt when started this way on all OEM skins).
 * - More importantly it is a user-trust decision: a VPN that silently comes
 *   back up after a reboot without the user tapping anything is the classic
 *   "can't turn it off" anti-pattern, and here it would also resume a PAID,
 *   metered session.
 *
 * Instead the receiver schedules the [KeepaliveWorker] watchdog (which
 * survives reboots as a persisted periodic work request anyway) and posts a
 * high-importance notification telling the user their session was
 * interrupted, with a tap-to-open action to reconnect.
 */
@AndroidEntryPoint
class BootCompletedReceiver : BroadcastReceiver() {

    @Inject
    lateinit var sessionStore: ActiveSessionStore

    @Inject
    lateinit var notificationCenter: NotificationCenter

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val pendingResult = goAsync()
        runBlocking {
            try {
                withTimeout(BOOT_HANDLER_TIMEOUT_MS) {
                    if (sessionStore.load() != null) {
                        KeepaliveWorker.schedule(context)
                        notificationCenter.showInterrupted()
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        /** goAsync() budget; the system kills the process after ~10s. */
        const val BOOT_HANDLER_TIMEOUT_MS = 10_000L
    }
}
