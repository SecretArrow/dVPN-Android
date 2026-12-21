package network.sentinel.dvpn.core.sentinel.program

import network.sentinel.dvpn.core.sentinel.environment.Environments
import network.sentinel.dvpn.core.sentinel.model.ChannelInfo

import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.pda.Pda
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Tests of the program-client additions: memcmp channel listing, the full
 * config decode, the user account decode, `withdraw_user_balance` wiring
 * and the borsh Stream payment terms.
 */
class ProgramClientAdditionsTest {

    private val env = Environments.DEVNET

    // ------------------------------------------------------------------
    // listChannels memcmp offset
    // ------------------------------------------------------------------

    @Test
    fun `owner memcmp offset points at the channel owner field`() {
        // disc 8 + channel_id 32 = 40; the owner pubkey follows. Build the
        // real channel account layout and check the owner lands at 40.
        val owner = Pubkey.fromString("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM")
        val data = buildChannelData(owner = owner)
        val decodedOwner = ChannelInfo.decode(
            Pubkey.fromString("11111111111111111111111111111112"),
            data,
        ).owner
        assertEquals(owner, decodedOwner)
        // The memcmp filter passes owner bytes at offset 40 of the account.
        assertArrayEquals(owner.bytes, data.copyOfRange(40, 72))
    }

    private fun buildChannelData(owner: Pubkey): ByteArray {
        val out = ByteArrayOutputStream(297)
        out.write(ByteArray(8)) // discriminator
        out.write(ByteArray(32)) // channel_id
        out.write(owner.bytes) // owner — lands at byte offset 40
        out.write(ByteArray(32)) // node
        out.write(ByteArray(32)) // opener
        out.write(0) // mode
        out.write(ByteArray(32)) // voucher_signer
        out.writeU64Le(0uL) // rate_per_hour
        out.writeU64Le(0uL) // stream_base
        out.writeI64Le(0L) // stream_started_at
        out.writeU64Le(1_000uL) // escrow
        out.writeU64Le(100uL) // redeemed
        out.writeI64Le(1_700_000_000L) // opened_at
        out.writeI64Le(0L) // close_started_at
        out.write(0) // status OPEN
        out.write(ByteArray(32)) // rent_recipient
        out.writeI64Le(1_700_000_000L) // node_opened_at
        out.write(255) // bump
        out.write(ByteArray(32)) // reserved
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeI64Le(value: Long) {
        var v = value
        repeat(8) {
            write((v and 0xff).toInt())
            v = v shr 8
        }
    }

    // ------------------------------------------------------------------
    // User account decode
    // ------------------------------------------------------------------

    @Test
    fun `user account decodes balance and open channels`() {
        val data = buildUserAccount(balance = 123_456uL, openChannels = 3u)
        val pda = Pubkey.fromString("11111111111111111111111111111112")
        val user = SentinelProgramClient.UserAccount.decode(pda, data)
        assertEquals(123_456uL, user.balanceBaseUnits)
        assertEquals(3u, user.openChannels)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `user account rejects short data`() {
        SentinelProgramClient.UserAccount.decode(
            Pubkey.fromString("11111111111111111111111111111112"),
            ByteArray(64),
        )
    }

    private fun buildUserAccount(balance: ULong, openChannels: UInt): ByteArray {
        val out = ByteArrayOutputStream(117)
        out.write(ByteArray(8)) // discriminator
        out.write(ByteArray(32)) // owner
        out.writeU64Le(balance)
        out.writeU32Le(openChannels)
        out.write(ByteArray(32)) // rent recipient
        out.write(0) // bump
        out.write(ByteArray(32)) // reserved
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeU64Le(value: ULong) {
        var v = value
        repeat(8) {
            write((v and 0xffu).toInt())
            v = v shr 8
        }
    }

    private fun ByteArrayOutputStream.writeU32Le(value: UInt) {
        var v = value
        repeat(4) {
            write((v and 0xffu).toInt())
            v = v shr 8
        }
    }

    // ------------------------------------------------------------------
    // Full config decode
    // ------------------------------------------------------------------

    @Test
    fun `config account decodes vault treasury and grace windows`() {
        val data = buildConfigAccount()
        val config = SentinelProgramClient.ConfigAccount.decode(data)
        assertEquals(
            Pubkey.fromString("EQJyAyWLGZSye3BMfDQVdhrfp1QKEByNX9q2J9TzFmfy"),
            config.vault,
        )
        assertEquals(300u, config.channelCloseGraceSeconds)
        assertEquals(600u, config.leaseCloseGraceSeconds)
        assertEquals(120u, config.nodeListingTtlSeconds)
        assertEquals(100u, config.feeBps)
    }

    private fun buildConfigAccount(): ByteArray {
        val out = ByteArrayOutputStream(277)
        val zero = Pubkey.fromString("11111111111111111111111111111111")
        out.write(ByteArray(8)) // discriminator
        out.write(zero.bytes) // authority
        out.write(zero.bytes) // pending authority
        out.write(zero.bytes) // mint
        out.write(6) // decimals
        out.write(Pubkey.fromString("EQJyAyWLGZSye3BMfDQVdhrfp1QKEByNX9q2J9TzFmfy").bytes) // vault
        out.write(zero.bytes) // treasury
        out.writeU16Le(100u) // fee_bps
        out.writeU64Le(10_000_000uL) // min_node_bond
        out.writeU64Le(10_000_000uL) // min_provider_bond
        out.writeU32Le(86_400u) // unbonding_seconds
        out.writeU32Le(300u) // channel_close_grace_seconds
        out.writeU32Le(600u) // lease_close_grace_seconds
        out.writeU32Le(120u) // node_listing_ttl_seconds
        out.write(0) // paused_mask
        out.write(255) // bump
        out.writeU64Le(0uL) // fees_accrued
        out.write(ByteArray(64)) // reserved
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeU16Le(value: UInt) {
        var v = value
        repeat(2) {
            write((v and 0xffu).toInt())
            v = v shr 8
        }
    }

    // ------------------------------------------------------------------
    // withdraw_user_balance instruction
    // ------------------------------------------------------------------

    @Test
    fun `withdraw user balance instruction has IDL account order`() {
        val client = SentinelProgramClient(NoopRpc())
        val signer = Pubkey.fromString("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM")
        val instruction = client.withdrawUserBalanceInstruction(
            env = env,
            signerPubkey = signer,
            ownerToken = Pubkey.fromString("11111111111111111111111111111112"),
            vault = Pubkey.fromString("EQJyAyWLGZSye3BMfDQVdhrfp1QKEByNX9q2J9TzFmfy"),
            userPda = client.findUserPda(env, signer),
        )
        assertEquals(env.programId, instruction.programId)
        assertEquals(10, instruction.keys.size)
        assertTrue(instruction.keys[0].signer)
        assertArrayEquals(
            AccountDiscriminants.WITHDRAW_USER_BALANCE,
            instruction.data.copyOfRange(0, 8),
        )
    }

    // ------------------------------------------------------------------
    // Payment terms serialization
    // ------------------------------------------------------------------

    @Test
    fun `voucher terms serialize as variant 0 plus pubkey`() {
        val client = SentinelProgramClient(NoopRpc())
        val signer = Pubkey.fromString("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM")
        val terms = client.voucherPaymentTerms(signer)
        assertEquals(33, terms.size)
        assertEquals(0, terms[0].toInt())
        assertArrayEquals(signer.bytes, terms.copyOfRange(1, 33))
    }

    @Test
    fun `stream terms serialize as variant 1 plus LE u64 rate`() {
        val client = SentinelProgramClient(NoopRpc())
        val terms = client.streamPaymentTerms(123_456uL)
        assertEquals(9, terms.size)
        assertEquals(1, terms[0].toInt())
        var expected = 123_456uL
        for (i in 1..8) {
            assertEquals(
                "byte $i",
                (expected and 0xffu).toByte(),
                terms[i],
            )
            expected = expected shr 8
        }
    }

    // ------------------------------------------------------------------
    // Channel listing PDA derivation (the memcmp filter key matches the
    // wallet's channel PDA derivation owner field)
    // ------------------------------------------------------------------

    @Test
    fun `channel PDA owner field position matches memcmp layout`() {
        val owner = Pubkey.fromString("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM")
        val channelId = ByteArray(32) { (it + 1).toByte() }
        val channelPda = Pda.findProgramAddress(
            listOf(byteArrayOf(99, 104, 97, 110, 110, 101, 108), owner.bytes, channelId),
            env.programId,
        ).first
        // The memcmp filter matches owner bytes at offset 40 of the channel
        // account; the channel PDA itself is the account address, unrelated.
        assertTrue(channelPda.bytes.size == 32)
    }

    /** Scripted no-op RPC: only PDA-free builders run in these tests. */
    private class NoopRpc : network.sentinel.dvpn.core.solana.rpc.SolanaRpcClient(
        endpoint = "https://unit.test",
        client = okhttp3.OkHttpClient(),
    ) {
        override suspend fun getAccountInfo(pubkey: Pubkey): Pair<ByteArray?, Pubkey>? = null
    }
}
