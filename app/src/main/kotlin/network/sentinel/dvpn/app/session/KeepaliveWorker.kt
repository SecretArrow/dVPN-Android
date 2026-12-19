package network.sentinel.dvpn.app.session

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import network.sentinel.dvpn.core.vpn.ActiveSessionStore
import java.util.concurrent.TimeUnit

/**
 * WorkManager watchdog for persisted dVPN sessions.
 *
 * ## Purpose
 *
 * The real-time keepalive (voucher settlement, escrow top-ups, session status
 * refresh) runs inside the app process via [SessionOrchestrator]'s own scope
 * while the VPN foreground service keeps the process alive. This worker is
 * the belt-and-braces fallback for the case where the OS kills the
 * foreground service AND the process (Doze deep sleep, aggressive OEM
 * battery managers): a persisted session exists but nothing in-memory knows
 * about it.
 *
 * ## Cadence
 *
 * Every 20 minutes (battery-friendly; billing drift within one period is
 * bounded by the escrow already locked in the channel). When it finds a
 * persisted session whose orchestrator is not connected, it triggers
 * [SessionOrchestrator.reattachAfterProcessDeath], which opens a fresh node
 * session on the still-escrowed channel and restarts the tunnel — the FGS
 * start from a WorkManager context is permitted because the app holds the
 * VPN permission and the session is user-approved.
 *
 * When no session is persisted the worker still returns success (and the
 * periodic request stays registered harmlessly; [cancel] removes it when the
 * user ends a session cleanly).
 */
@HiltWorker
class KeepaliveWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val orchestrator: SessionOrchestrator,
    private val sessionStore: ActiveSessionStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val persisted = sessionStore.load() ?: return Result.success()

        val event = orchestrator.sessionState.value.event
        if (event !is SessionEvent.Connected && !orchestrator.sessionState.value.isBusy) {
            // Process died or was killed while a session was persisted:
            // re-attach (new node session on the same channel + fresh keys).
            orchestrator.reattachAfterProcessDeath(persisted)
        }
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "dvpn_keepalive"
        private const val INTERVAL_MINUTES = 20L

        /**
         * Registers the 20-minute periodic watchdog. KEEP policy: an existing
         * schedule is never replaced/reset by a re-registration.
         */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<KeepaliveWorker>(
                INTERVAL_MINUTES,
                TimeUnit.MINUTES,
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** Removes the watchdog (called when the user ends the session cleanly). */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
