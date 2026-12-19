package network.sentinel.dvpn.core.sentinel.environment

import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * A deployable Sentinel network environment: cluster RPC endpoint, program
 * and mint addresses, explorer base URL and display metadata.
 */
data class SentinelEnvironment(
    val id: String,
    val displayName: String,
    val networkName: String,
    val rpcUrl: String,
    val programId: Pubkey,
    val mint: Pubkey,
    val explorerUrl: String,
    val currencySymbol: String,
    val isDevnet: Boolean,
)

/**
 * Registry of the environments the app can connect to.
 *
 * Sentinel has NOT published a Mainnet program deployment yet: the official
 * Makefile's mainnet build flags are still empty as of 2026-12. The app
 * therefore ships a Devnet environment only. Mainnet can be enabled later by
 * appending an entry to [all] once the program and mint addresses are
 * published; the UI keeps a disabled "Mainnet" option that stays gated until
 * then.
 */
object Environments {

    /** Solana Devnet with the Sentinel dVPN program under active development. */
    val DEVNET = SentinelEnvironment(
        id = "devnet",
        displayName = "Solana Devnet",
        networkName = "devnet",
        rpcUrl = "https://api.devnet.solana.com",
        programId = Pubkey.fromString("J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs"),
        mint = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa"),
        explorerUrl = "https://explorer.solana.com",
        currencySymbol = "DVPN",
        isDevnet = true,
    )

    /** All environments available in the app, preferred one first. */
    fun all(): List<SentinelEnvironment> = listOf(DEVNET)

    /**
     * Looks up an environment by [id]. Falls back to [DEVNET] when the id is
     * unknown, so persisted settings can never produce an invalid target.
     */
    fun byId(id: String): SentinelEnvironment =
        all().find { it.id == id } ?: DEVNET
}
