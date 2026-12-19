package network.sentinel.dvpn.core.sentinel.environment

import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * A deployable Sentinel network environment: cluster RPC endpoint, program
 * and mint addresses, explorer base URL and display metadata.
 *
 * @param decimals the DVPN mint's decimals — the scale between base units
 *   and whole tokens (Devnet Token-2022 mint has 6, the legacy Mainnet SPL
 *   token has 8). Every amount conversion MUST use this, never a hard-coded
 *   10^8.
 * @param explorerAddressUrl template for viewing an address; `%s` is the
 *   Base58 pubkey. Must carry the cluster parameter for non-mainnet
 *   networks (e.g. `?cluster=devnet`) so explorers open the right data.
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
    val decimals: Int = 6,
    val explorerAddressUrl: String = "https://solscan.io/account/%s?cluster=devnet",
) {
    /** Base units per one whole token on this environment's mint. */
    val baseUnitsPerToken: ULong = 10uL.let { factor ->
        var result = 1uL
        repeat(decimals) { result *= factor }
        result
    }
}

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
        explorerUrl = "https://solscan.io",
        currencySymbol = "DVPN",
        isDevnet = true,
        decimals = 6,
        explorerAddressUrl = "https://solscan.io/account/%s?cluster=devnet",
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
