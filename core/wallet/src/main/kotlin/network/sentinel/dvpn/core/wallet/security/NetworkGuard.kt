package network.sentinel.dvpn.core.wallet.security

import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.programs.Programs
import javax.inject.Inject

/**
 * Thrown when a transaction references a program that is not part of the
 * active network environment (e.g. a devnet wallet signing a mainnet program
 * transaction — a classic funds-loss bug class after an environment switch).
 */
class CrossNetworkException(
    val programId: Pubkey,
    val activeProgramId: Pubkey
) : Exception(
    "Program $programId is not allowed in the active network environment " +
        "(active program $activeProgramId)"
)

/**
 * Allowlist guard ensuring a transaction's instruction program ids all
 * belong to the active network environment before the wallet signs it.
 *
 * The wallet module cannot depend on the sentinel module (dependency
 * direction: sentinel -> wallet would be wrong; wallet defines the allowlist
 * locally), so the active environment's program id is passed in by the
 * caller.
 */
class NetworkGuard @Inject constructor() {

    /**
     * The set of program ids allowed in the environment identified by
     * [programId]: the environment program itself, the System program,
     * SPL Token-2022 and the ATA program.
     */
    fun allowedProgramIds(programId: Pubkey): Set<Pubkey> =
        setOf(programId, Pubkey.SYSTEM, Programs.TOKEN_2022, Programs.ATA)

    /**
     * Asserts that every program id in [instructionProgramIds] is allowed in
     * the environment whose own program id is [activeProgramId].
     *
     * @throws CrossNetworkException naming the first offending program.
     */
    fun assertTransactionAllowed(activeProgramId: Pubkey, instructionProgramIds: List<Pubkey>) {
        val allowed = allowedProgramIds(activeProgramId)
        val offender = instructionProgramIds.firstOrNull { it !in allowed }
        if (offender != null) {
            throw CrossNetworkException(offender, activeProgramId)
        }
    }
}
