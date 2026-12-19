package network.sentinel.dvpn.app.system

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Runtime helpers for the `POST_NOTIFICATIONS` permission (API 33+).
 *
 * The VPN foreground-service notification is posted by the system and is
 * exempt from this permission; what it gates here are the app-layer event and
 * alert notifications (connected/reconnecting/tunnel lost/escrow low...).
 *
 * ## Intended UI flow (owned by the UI layer, documented here for reference)
 *
 * 1. On first launch (or before the first connect) the activity checks
 *    [isGranted]; when false it registers
 *    `registerForActivityResult(ActivityResultContracts.RequestPermission())`
 *    and launches the request with [Manifest.permission.POST_NOTIFICATIONS].
 * 2. If the user denied twice, [shouldShowRationale] returns false and the UI
 *    should deep-link to the app notification settings instead of re-asking.
 */
object NotificationPermissionHelper {

    /**
     * True when event/alert notifications may be posted: always before API 33
     * (install-time permission), on 33+ only when the runtime grant exists.
     */
    fun isGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * True when the system says the user should be shown a rationale before
     * the next request (denied once, not permanently). Always false before
     * API 33 where no request ever happens.
     */
    fun shouldShowRationale(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }
}
