package network.sentinel.dvpn.app.system

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The *ungranted* half of the POST_NOTIFICATIONS helper tests: no
 * GrantPermissionRule here, so Robolectric's default (no runtime
 * permissions granted) is observable.
 */
@RunWith(RobolectricTestRunner::class)
class NotificationPermissionHelperUngrantedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    @Config(sdk = [34])
    fun `on api 33plus ungranted permission reports denied`() {
        assertThat(NotificationPermissionHelper.isGranted(context)).isFalse()
    }

    @Test
    @Config(sdk = [34])
    fun `rationale is false when never asked`() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).get()
        assertThat(NotificationPermissionHelper.shouldShowRationale(activity)).isFalse()
    }
}
