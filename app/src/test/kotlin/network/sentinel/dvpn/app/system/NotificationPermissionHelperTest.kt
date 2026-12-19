package network.sentinel.dvpn.app.system

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.rule.GrantPermissionRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The *granted* half of the POST_NOTIFICATIONS helper tests. Kept in its own
 * class because [GrantPermissionRule] applies per class; the ungranted case
 * lives in [NotificationPermissionHelperUngrantedTest] without the rule.
 */
@RunWith(RobolectricTestRunner::class)
class NotificationPermissionHelperTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule
    val notificationPermission: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @Test
    @Config(sdk = [32])
    fun `below api 33 notifications are granted without runtime permission`() {
        assertThat(NotificationPermissionHelper.isGranted(context)).isTrue()
    }

    @Test
    @Config(sdk = [34])
    fun `on api 33plus granted permission reports granted`() {
        // GrantPermissionRule grants POST_NOTIFICATIONS before this test.
        assertThat(NotificationPermissionHelper.isGranted(context)).isTrue()
    }

    @Test
    @Config(sdk = [32])
    fun `rationale is never needed below api 33`() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).get()
        assertThat(NotificationPermissionHelper.shouldShowRationale(activity)).isFalse()
    }
}
