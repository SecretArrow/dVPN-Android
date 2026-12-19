package network.sentinel.dvpn.core.wallet.security

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.programs.Programs
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the cross-network transaction guard.
 */
class NetworkGuardTest {

    private val guard = NetworkGuard()

    /** A stand-in for the active environment's Sentinel program id. */
    private val sentinelProgram = Pubkey.fromString("47JTDtLBV3dKXvegLr5mw36rwsM7ZRYwNWM4FZru4URT")
    private val mainnetProgram = Pubkey.fromString("DinY8u1hWD36S3eiqf81mwi1jDzAn8mQRCGY8xozAFmA")

    @Test
    fun `allowed set contains all four programs`() {
        val allowed = guard.allowedProgramIds(sentinelProgram)
        assertThat(allowed).containsExactly(
            sentinelProgram,
            Pubkey.SYSTEM,
            Programs.TOKEN_2022,
            Programs.ATA
        )
        assertThat(allowed).hasSize(4)
    }

    @Test
    fun `allowed set differs per environment`() {
        val devnetAllowed = guard.allowedProgramIds(sentinelProgram)
        val mainnetAllowed = guard.allowedProgramIds(mainnetProgram)
        assertThat(devnetAllowed).isNotEqualTo(mainnetAllowed)
        assertThat(devnetAllowed).contains(sentinelProgram)
        assertThat(mainnetAllowed).doesNotContain(sentinelProgram)
    }

    @Test
    fun `transaction with only allowed programs passes`() {
        guard.assertTransactionAllowed(
            sentinelProgram,
            listOf(sentinelProgram, Pubkey.SYSTEM, Programs.TOKEN_2022, Programs.ATA)
        )
        // Empty instruction list is trivially allowed.
        guard.assertTransactionAllowed(sentinelProgram, emptyList())
    }

    @Test
    fun `foreign program throws CrossNetworkException`() {
        val thrown = try {
            guard.assertTransactionAllowed(
                sentinelProgram,
                listOf(Pubkey.SYSTEM, mainnetProgram, Programs.TOKEN_2022)
            )
            null
        } catch (e: CrossNetworkException) {
            e
        }
        assertThat(thrown).isNotNull()
        assertThat(thrown!!.programId).isEqualTo(mainnetProgram)
        assertThat(thrown.activeProgramId).isEqualTo(sentinelProgram)
        assertThat(thrown.message).contains(mainnetProgram.toString())
        assertThat(thrown.message).contains(sentinelProgram.toString())
    }

    @Test
    fun `all-foreign transaction reports first offender`() {
        val other1 = Pubkey.fromString("11111111111111111111111111111112")
        val other2 = Pubkey.fromString("11111111111111111111111111111113")
        val thrown = try {
            guard.assertTransactionAllowed(sentinelProgram, listOf(other2, other1))
            null
        } catch (e: CrossNetworkException) {
            e
        }
        assertTrue(thrown != null)
        assertThat(thrown!!.programId).isEqualTo(other2)
    }

    @Test
    fun `exception message is descriptive`() {
        val thrown = try {
            guard.assertTransactionAllowed(sentinelProgram, listOf(mainnetProgram))
            null
        } catch (e: CrossNetworkException) {
            e
        }
        assertThat(thrown!!.message)
            .isEqualTo(
                "Program $mainnetProgram is not allowed in the active network environment " +
                    "(active program $sentinelProgram)"
            )
    }
}
