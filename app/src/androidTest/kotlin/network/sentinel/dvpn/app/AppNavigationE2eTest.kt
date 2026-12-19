package network.sentinel.dvpn.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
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
 * CI emulators are slow to produce the first frame, so every test first
 * WAITS for a known dashboard string instead of assuming the hierarchy is
 * already composed (waitForIdle can return before the first composition).
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AppNavigationE2eTest {

    private val hiltRule = HiltAndroidRule(this)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    /**
     * Grants POST_NOTIFICATIONS before the activity launches. MainActivity
     * requests it on first composition (API 33+); without this rule the
     * system permission dialog covers the activity, pauses it and the
     * Compose hierarchy is never queryable — the exact failure seen on the
     * CI emulator ("topActivity=GrantPermissionsActivity").
     */
    @get:Rule
    val permissionRule: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule
    val rule: RuleChain = RuleChain.outerRule(hiltRule).around(composeRule)

    private fun firstWithText(text: String) =
        composeRule.onAllNodesWithText(text, substring = false).onFirst()

    /** Blocks until the first Compose frame shows [text] (30s CI timeout). */
    private fun awaitText(text: String) {
        composeRule.waitUntil(timeoutMillis = 30_000) {
            try {
                composeRule.onAllNodesWithText(text, substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            } catch (e: IllegalStateException) {
                false
            }
        }
    }

    /** Blocks until any of [texts] appears (the screen has several terminal states). */
    private fun awaitAnyText(vararg texts: String) {
        composeRule.waitUntil(timeoutMillis = 30_000) {
            try {
                texts.any { text ->
                    composeRule.onAllNodesWithText(text, substring = false)
                        .fetchSemanticsNodes().isNotEmpty()
                }
            } catch (e: IllegalStateException) {
                false
            }
        }
    }

    @Test
    fun appLaunchesToDashboardWithEmptyWalletState() {
        awaitText("Dashboard")
        firstWithText("Dashboard").assertIsDisplayed()
        // Fresh install: the dashboard invites the user to browse nodes.
        firstWithText("Browse nodes").assertIsDisplayed()
    }

    @Test
    fun bottomNavigationReachesAllFourTabs() {
        awaitText("Dashboard")

        firstWithText("Nodes").performClick()
        // The nodes tab loads asynchronously and the settled UI depends on
        // connectivity: a fetch error renders the 'Node list error' banner,
        // success with zero listed nodes shows 'No listed nodes found…', and
        // success with nodes shows the 'Search country or URI' bar. Wait for
        // ANY of the three terminal markers, then assert the tab header.
        awaitAnyText(
            "Node list error",
            "No listed nodes found",
            "Search country or URI",
        )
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
        awaitText("Dashboard")
        firstWithText("Wallet").performClick()
        composeRule.waitForIdle()
        firstWithText("Create wallet").performClick()
        composeRule.waitForIdle()
        // The create form opens; the 24-word seed screen is behind further
        // confirmation and is intentionally not asserted here (e2e stays
        // thin; wallet logic is unit-tested).
    }
}
