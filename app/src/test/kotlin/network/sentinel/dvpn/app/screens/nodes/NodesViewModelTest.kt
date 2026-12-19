package network.sentinel.dvpn.app.screens.nodes

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import network.sentinel.dvpn.app.session.SessionOrchestrator
import network.sentinel.dvpn.core.sentinel.discovery.NodeDiscovery
import network.sentinel.dvpn.core.sentinel.environment.Environments
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.sentinel.model.ProtocolBits
import network.sentinel.dvpn.core.sentinel.nodeapi.NodeApiClient
import network.sentinel.dvpn.core.sentinel.program.SentinelProgramClient
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.rpc.SolanaRpcClient
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Unit tests of [NodesViewModel] state transitions, driven through a real
 * [NodeDiscovery] whose RPC layer is scripted (no network):
 *
 *  - loading → data with the 6-decimals price conversion pinned,
 *  - loading → error as a visible terminal state (NOT silently "no nodes"),
 *  - refresh clearing a previous error.
 *
 * The session orchestrator dependency only supplies its `sessionState` flow;
 * a lazily-built real instance with no-op collaborators is fine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NodesViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    /** Scriptable RPC: answers getProgramAccounts from [result]. */
    private class ScriptedRpc(var result: Result<List<Pair<Pubkey, ByteArray>>>) :
        SolanaRpcClient("http://localhost:0/", OkHttpClient()) {
        var calls = 0
            private set

        override suspend fun getProgramAccounts(
            programId: Pubkey,
            dataSize: Long?,
        ): List<Pair<Pubkey, ByteArray>> {
            calls++
            return result.getOrThrow()
        }
    }

    /** Minimal 337-byte node account fixture builder. */
    private fun nodeAccountBytes(pricePerGb: ULong): ByteArray {
        val data = ByteArray(NodeInfo.ACCOUNT_DATA_SIZE)
        var i = 8 // skip the Anchor discriminator
        byteArrayOf(1).copyInto(data, i); i += 32 // nodeId
        Pubkey.fromString("AiBSirxWpUMTfwWSERGs77foUFCCnWEjckgSZvfZRabP")
            .bytes.copyInto(data, i); i += 32 // owner
        data[i++] = NodeInfo.STATUS_LISTED.toByte()
        i += 8 // listedAt i64
        var v = pricePerGb
        repeat(8) {
            data[i++] = (v and 0xFFuL).toByte(); v = v shr 8
        }
        i += 16 // channel price/hour + lease price/hour
        data[i++] = ProtocolBits.WIREGUARD.toByte()
        repeat(3) { data[i++] = 0 }
        data[i++] = 'S'.code.toByte()
        data[i++] = 'G'.code.toByte()
        val uri = "https://node1.example.com"
        data[i++] = uri.length.toByte()
        uri.toByteArray().copyInto(data, i)
        return data
    }

    private fun discovery(rpc: ScriptedRpc) = NodeDiscovery(
        program = SentinelProgramClient(rpc),
        nodeApi = NodeApiClient(),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `successful load emits data with six-decimal price`() = runTest(dispatcher) {
        val rpc = ScriptedRpc(
            Result.success(
                listOf(
                    Pair(
                        Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa"),
                        nodeAccountBytes(pricePerGb = 2_000_000uL), // 2 DVPN @ 6dp
                    ),
                ),
            ),
        )
        val vm = NodesViewModel(discovery(rpc), Environments.DEVNET, orchestrator())

        assertThat(vm.state.value).isInstanceOf(NodesUiState.Data::class.java)
        val data = vm.state.value as NodesUiState.Data
        assertThat(data.error).isNull()
        assertThat(data.items).hasSize(1)
        // 2_000_000 base units / 1e6 (Devnet mint decimals) = 2.0 DVPN/GB.
        assertThat(data.items.single().pricePerGbDvpn).isEqualTo(2.0)
        assertThat(data.items.single().wireguard).isTrue()
        assertThat(data.items.single().country).isEqualTo("SG")
        assertThat(rpc.calls).isEqualTo(1)
    }

    @Test
    fun `failed load emits error terminal state`() = runTest(dispatcher) {
        val rpc = ScriptedRpc(Result.failure(IllegalStateException("rpc down")))
        val vm = NodesViewModel(discovery(rpc), Environments.DEVNET, orchestrator())

        vm.state.test {
            assertThat(awaitItem()).isEqualTo(NodesUiState.Loading)
            val state = awaitItem()
            assertThat(state).isInstanceOf(NodesUiState.Data::class.java)
            val data = state as NodesUiState.Data
            assertThat(data.items).isEmpty()
            assertThat(data.error).isEqualTo("rpc down")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `refresh clears a previous error`() = runTest(dispatcher) {
        val rpc = ScriptedRpc(Result.failure(IllegalStateException("rpc down")))
        val vm = NodesViewModel(discovery(rpc), Environments.DEVNET, orchestrator())
        assertThat((vm.state.value as NodesUiState.Data).error).isEqualTo("rpc down")

        rpc.result = Result.success(
            listOf(
                Pair(
                    Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa"),
                    nodeAccountBytes(pricePerGb = 500_000uL), // 0.5 DVPN @ 6dp
                ),
            ),
        )
        vm.refresh()

        val data = vm.state.value as NodesUiState.Data
        assertThat(data.error).isNull()
        assertThat(data.items).hasSize(1)
        assertThat(data.items.single().pricePerGbDvpn).isEqualTo(0.5)
        assertThat(rpc.calls).isEqualTo(2)
    }

    private fun orchestrator(): SessionOrchestrator {
        val context = androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.content.Context>()
        return SessionOrchestrator(
            context = context,
            vpnTunnel = network.sentinel.dvpn.core.vpn.VpnTunnel(context),
            programClient = SentinelProgramClient(
                SolanaRpcClient("http://localhost:0/", OkHttpClient()),
            ),
            nodeApi = NodeApiClient(),
            walletManager = network.sentinel.dvpn.core.wallet.WalletManager(context),
            sessionStore = network.sentinel.dvpn.core.vpn.ActiveSessionStore(context),
            notificationCenter = network.sentinel.dvpn.app.notifications
                .NotificationCenter(context),
            appSettings = network.sentinel.dvpn.app.settings.AppSettingsStore(context),
            environment = Environments.DEVNET,
        )
    }
}
