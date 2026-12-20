package network.sentinel.dvpn.core.sentinel.program

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.programs.Programs
import network.sentinel.dvpn.core.solana.rpc.SolanaRpcClient
import okhttp3.OkHttpClient
import org.junit.Test
import java.security.MessageDigest

/**
 * Verifies the on-chain wire format of the channel instructions against the
 * devnet deployment (facts established by inspecting live transactions and
 * simulateTransaction runs on 2026-12-20):
 *
 * - Instruction discriminants are the FORWARD first 8 bytes of
 *   sha256("global:<snake_case>"), NOT reversed.
 * - The grant slot uses the PROGRAM id as the neutral placeholder.
 * - The vault is a stored field of the config account (offset 105), not a
 *   derived ATA.
 * - owner_token must be writable.
 */
class ChannelInstructionWireTest {

    private val env = SentinelEnvironment(
        id = "test", displayName = "test", networkName = "test",
        rpcUrl = "https://rpc.test", programId = Pubkey.fromString("J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs"),
        mint = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa"),
        explorerUrl = "https://x", currencySymbol = "DVPN", isDevnet = true, decimals = 6,
    )

    private val signer = Pubkey.fromString("BrUQLdPLw4BwQo9EuBqDtnAkztjJYXNTCc2PGV8Rsqgv")
    private val nodePda = Pubkey.fromString("Kg96W7ScKBycWHjDyoTPxeQZTv7ry15P7Ug663rC7yf")
    private val vault = Pubkey.fromString("EQJyAyWLGZSye3BMfDQVdhrfp1QKEByNX9q2J9TzFmfy")
    private val ownerToken = Pubkey.fromString("Ea2N8xhfDY3E4vKotnU118GSRd7APdEBaLQnUUVFuZ1h")
    private val voucherSigner = Pubkey.fromString("82iNkf9ueF6joJd3LdDSqTKUnnvvrTuvxD6JPcWy3RkK")
    private val channelId = ByteArray(32) { (it + 1).toByte() }

    private fun sha256(b: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(b.toByteArray())

    @Test
    fun `discriminants are forward sha256 of global name`() {
        assertThat(AccountDiscriminants.OPEN_CHANNEL)
            .isEqualTo(sha256("global:open_channel").copyOfRange(0, 8))
        assertThat(AccountDiscriminants.FUND_CHANNELS)
            .isEqualTo(sha256("global:fund_channels").copyOfRange(0, 8))
        assertThat(AccountDiscriminants.START_CLOSE_CHANNEL)
            .isEqualTo(sha256("global:start_close_channel").copyOfRange(0, 8))
        assertThat(AccountDiscriminants.CLOSE_CHANNEL)
            .isEqualTo(sha256("global:close_channel").copyOfRange(0, 8))
        assertThat(AccountDiscriminants.REDEEM_CHANNEL_VOUCHERS)
            .isEqualTo(sha256("global:redeem_channel_vouchers").copyOfRange(0, 8))
        // Exact devnet-verified values (from live open_channel transactions).
        assertThat(AccountDiscriminants.OPEN_CHANNEL)
            .isEqualTo(hex("5b2dfd478ca66b6d"))
    }

    @Test
    fun `openChannel instruction uses program id as grant placeholder and writable owner token`() {
        val ix = SentinelProgramClient(NoopRpc()).openChannelInstruction(
            env = env,
            signerPubkey = signer,
            nodePda = nodePda,
            channelId = channelId,
            escrowBaseUnits = 200_000uL,
            voucherSignerPubkey = voucherSigner,
            vault = vault,
            ownerToken = ownerToken,
        )
        assertThat(ix.keys).hasSize(13)
        // grant slot (#3) = the dVPN program id, NOT the system program:
        assertThat(ix.keys[3].pubkey).isEqualTo(env.programId)
        // vault (#7) is the passed-in stored vault:
        assertThat(ix.keys[7].pubkey).isEqualTo(vault)
        assertThat(ix.keys[7].writable).isTrue()
        // owner_token (#9) is the wallet's funded token account and writable:
        assertThat(ix.keys[9].pubkey).isEqualTo(ownerToken)
        assertThat(ix.keys[9].writable).isTrue()
        // data: disc + channelId + escrow + terms tag + voucher signer
        val data = ix.data
        assertThat(data.copyOfRange(0, 8)).isEqualTo(AccountDiscriminants.OPEN_CHANNEL)
        assertThat(data.copyOfRange(8, 40)).isEqualTo(channelId)
        assertThat(data.copyOfRange(40, 48)).isEqualTo(
            byteArrayOf(
                0x40.toByte(), 0x0d.toByte(), 0x03, 0, 0, 0, 0, 0,
            ), // 200_000 LE
        )
        assertThat(data[48]).isEqualTo(0) // PaymentTerms::Voucher
        assertThat(data.copyOfRange(49, 81)).isEqualTo(voucherSigner.bytes)
    }

    @Test
    fun `fundChannels instruction uses program id grant and writable owner token`() {
        val channelPda = Pubkey.fromString("9GNnrcC8BYQKVfudMDsqkTAdgznqLCds3nvQbiMfASRN")
        val ix = SentinelProgramClient(NoopRpc()).fundChannelsInstruction(
            env = env,
            signerPubkey = signer,
            channelPda = channelPda,
            amount = 1_000_000uL,
            vault = vault,
            ownerToken = ownerToken,
        )
        // grant slot (#4) = program id:
        assertThat(ix.keys[4].pubkey).isEqualTo(env.programId)
        // vault (#5) writable, owner_token (#7) writable:
        assertThat(ix.keys[5].pubkey).isEqualTo(vault)
        assertThat(ix.keys[5].writable).isTrue()
        assertThat(ix.keys[7].pubkey).isEqualTo(ownerToken)
        assertThat(ix.keys[7].writable).isTrue()
        // data: disc + borsh vec<u64> with one amount
        assertThat(ix.data.copyOfRange(0, 8)).isEqualTo(AccountDiscriminants.FUND_CHANNELS)
        assertThat(ix.data.copyOfRange(8, 12)).isEqualTo(byteArrayOf(1, 0, 0, 0))
        assertThat(ix.data.copyOfRange(12, 20)).isEqualTo(
            byteArrayOf(0x40.toByte(), 0x42.toByte(), 0x0f.toByte(), 0, 0, 0, 0, 0), // 1_000_000 LE
        )
    }

    @Test
    fun `ConfigAccount decodes the stored vault at offset 105`() {
        val data = ByteArray(277)
        System.arraycopy(vault.bytes, 0, data, 105, 32)
        val config = SentinelProgramClient.ConfigAccount.decode(data)
        assertThat(config.vault).isEqualTo(vault)
    }

    @Test
    fun `startCloseChannel uses program id grant placeholder`() {
        // Verified against a live successful devnet start_close_channel tx:
        // accounts = [signer, config, channel, PROGRAM].
        val channelPda = Pubkey.fromString("9GNnrcC8BYQKVfudMDsqkTAdgznqLCds3nvQbiMfASRN")
        val client = SentinelProgramClient(NoopRpc())
        val ix = client.startCloseChannelInstruction(
            env = env,
            signerPubkey = signer,
            channelPda = channelPda,
        )
        assertThat(ix.keys).hasSize(4)
        assertThat(ix.keys[0].pubkey).isEqualTo(signer)
        assertThat(ix.keys[0].signer).isTrue()
        // config = PDA[b"config"] under this test environment's program id
        // (the devnet fixture address Cu5vo… belongs to the real program id).
        assertThat(ix.keys[1].pubkey).isEqualTo(client.findConfigPda(env))
        assertThat(ix.keys[2].pubkey).isEqualTo(channelPda)
        assertThat(ix.keys[2].writable).isTrue()
        assertThat(ix.keys[3].pubkey).isEqualTo(env.programId)
        assertThat(ix.keys[3].writable).isFalse()
        assertThat(ix.data.copyOfRange(0, 8))
            .isEqualTo(AccountDiscriminants.START_CLOSE_CHANNEL)
    }

    @Test
    fun `closeChannel uses program id grant placeholder and writable rent recipient`() {
        val channelPda = Pubkey.fromString("9GNnrcC8BYQKVfudMDsqkTAdgznqLCds3nvQbiMfASRN")
        val userPda = Pubkey.fromString("JBg9Rcf7ygws1kUWRvSJpHDfFmiuMgiKnJ5Jz8y8RA25")
        val nodePda = Pubkey.fromString("7vfACxthUe1eRF3XUUqrJD37Q7QbFTmzNCha22PnyNHc")
        val ix = SentinelProgramClient(NoopRpc()).closeChannelInstruction(
            env = env,
            signerPubkey = signer,
            channelPda = channelPda,
            userPda = userPda,
            nodePda = nodePda,
            rentRecipient = signer,
        )
        assertThat(ix.keys).hasSize(7)
        // grant slot (#4) = program id, NOT system:
        assertThat(ix.keys[4].pubkey).isEqualTo(env.programId)
        // rent recipient receives lamports → writable:
        assertThat(ix.keys[6].pubkey).isEqualTo(signer)
        assertThat(ix.keys[6].writable).isTrue()
        assertThat(ix.data.copyOfRange(0, 8))
            .isEqualTo(AccountDiscriminants.CLOSE_CHANNEL)
    }

    @Test
    fun `ConfigAccount rejects short data`() {
        val threw = try {
            SentinelProgramClient.ConfigAccount.decode(ByteArray(100)); false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertThat(threw).isTrue()
    }

    @Test
    fun `vaultOf reads chain config and caches`() = runTest {
        val rpc = ScriptedRpc(vault)
        val client = SentinelProgramClient(rpc)
        val v1 = client.vaultOf(env).getOrThrow()
        assertThat(v1).isEqualTo(vault)
        assertThat(rpc.getCalls).isEqualTo(1)
        // second call served from cache:
        val v2 = client.vaultOf(env).getOrThrow()
        assertThat(v2).isEqualTo(vault)
        assertThat(rpc.getCalls).isEqualTo(1)
    }

    @Test
    fun `vaultOf fails when config account missing`() = runTest {
        val client = SentinelProgramClient(ScriptedRpc(null))
        val result = client.vaultOf(env)
        assertThat(result.isFailure).isTrue()
    }

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { i ->
            ((Character.digit(s[i * 2], 16) shl 4) + Character.digit(s[i * 2 + 1], 16)).toByte()
        }

    /** RPC stub that never gets called by the pure instruction builders. */
    private class NoopRpc : SolanaRpcClient("https://noop.test", OkHttpClient()) {
        override suspend fun getAccountInfo(pubkey: Pubkey): Pair<ByteArray?, Pubkey>? = null
    }

    /** RPC stub returning a synthetic config account holding [vault]. */
    private class ScriptedRpc(private val vault: Pubkey?) : SolanaRpcClient(
        "https://scripted.test",
        OkHttpClient(),
    ) {
        var getCalls = 0
        override suspend fun getAccountInfo(pubkey: Pubkey): Pair<ByteArray?, Pubkey>? {
            if (vault == null) return null
            getCalls++
            val data = ByteArray(277)
            System.arraycopy(vault.bytes, 0, data, 105, 32)
            return Pair(data, Programs.TOKEN_2022)
        }
    }
}
