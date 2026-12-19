package network.sentinel.dvpn.app.system

import android.app.Activity
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Robolectric tests for the POST_NOTIFICATIONS runtime-permission helper.
 */
@RunWith(RobolectricTestRunner::class)
class NotificationPermissionHelperTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    @Config(sdk = [32])
    fun `below api 33 notifications are granted without runtime permission`() {
        assertThat(NotificationPermissionHelper.isGranted(context)).isTrue()
    }

    @Test
    @Config(sdk = [34])
    fun `on api 33plus ungranted permission reports denied`() {
        // Robolectric starts with no runtime permissions granted.
        assertThat(NotificationPermissionHelper.isGranted(context)).isFalse()
    }

    @Test
    @Config(sdk = [34])
    fun `on api 33plus granted permission reports granted`() {
        val pm = context.packageManager
        org.robolectric.Shadows.shadowOf(pm).grantPermissions(
            android.Manifest.permission.POST_NOTIFICATIONS,
        )
        assertThat(NotificationPermissionHelper.isGranted(context)).isTrue()
    }

    @Test
    @Config(sdk = [32])
    fun `rationale is never needed below api 33`() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        assertThat(NotificationPermissionHelper.shouldShowRationale(activity)).isFalse()
    }}
