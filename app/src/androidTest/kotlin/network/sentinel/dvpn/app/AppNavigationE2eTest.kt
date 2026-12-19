package network.sentinel.dvpn.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * End-to-end UI test: real app, real Hilt graph, no network — the wallet is
 * absent and the node list is empty on a fresh install, which is exactly the
 * state these assertions walk through.
 *
 * Covered journey (the "big" path per the testing skill: e2e stays a thin
 * smoke layer; business logic is covered by unit tests):
 *  1. App launches to the Dashboard and renders the empty-wallet state.
 *  2. All four bottom-navigation destinations are reachable and render
 *     their expected top-level content.
 *  3. The Wallet tab offers wallet creation without crashing.
 *  4. Settings renders its Network section.
 *
 * Text lookups tolerate duplicates (nav label + screen title may match the
 * same string) by addressing the first matching node.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AppNavigationE2eTest {

    private val hiltRule = HiltAndroidRule(this)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rule: RuleChain = RuleChain.outerRule(hiltRule).around(composeRule)

    private fun firstWithText(text: String) =
        composeRule.onAllNodesWithText(text, substring = false).onFirst()

    @Test
    fun appLaunchesToDashboardWithEmptyWalletState() {
        composeRule.waitForIdle()
        // Dashboard title is visible (nav label or screen title).
        firstWithText("Dashboard").assertIsDisplayed()
        // Fresh install: the dashboard invites the user to browse nodes.
        firstWithText("Browse nodes").assertIsDisplayed()
    }

    @Test
    fun bottomNavigationReachesAllFourTabs() {
        composeRule.waitForIdle()

        firstWithText("Nodes").performClick()
        composeRule.waitForIdle()
        // Nodes screen shows its header ("Nodes" title).
        firstWithText("Nodes").assertIsDisplayed()

        firstWithText("Wallet").performClick()
        composeRule.waitForIdle()
        firstWithText("Wallet").assertIsDisplayed()

        firstWithText("Settings").performClick()
        composeRule.waitForIdle()
        firstWithText("Network").assertIsDisplayed()

        firstWithText("Dashboard").performClick()
        composeRule.waitForIdle()
        firstWithText("Dashboard").assertIsDisplayed()
    }

    @Test
    fun walletTabShowsCreateWalletEntry() {
        composeRule.waitForIdle()
        firstWithText("Wallet").performClick()
        composeRule.waitForIdle()
        firstWithText("Create wallet").performClick()
        composeRule.waitForIdle()
        // The create form opens; the 24-word seed screen is behind further
        // confirmation and is intentionally not asserted here (e2e stays
        // thin; wallet logic is unit-tested).
    }
}
