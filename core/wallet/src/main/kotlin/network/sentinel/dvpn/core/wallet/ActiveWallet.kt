package network.sentinel.dvpn.core.wallet

import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * The currently active wallet, exposed to the UI and protocol layers as a
 * non-secret value: only the public key and a display label.
 */
data class ActiveWallet(
    val publicKey: Pubkey,
    val label: String = "Main Wallet"
)
