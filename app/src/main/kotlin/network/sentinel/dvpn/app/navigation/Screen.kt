package network.sentinel.dvpn.app.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe navigation destinations (navigation-compose 2.8.x with
 * kotlinx.serialization routes).
 */
sealed interface Screen {

    /** Connection status, balances and the primary connect card. */
    @Serializable
    data object Dashboard : Screen

    /** Node discovery list with health badges, search and sorting. */
    @Serializable
    data object Nodes : Screen

    /** Wallet lifecycle: create/import/unlock, balances, channels, wipe. */
    @Serializable
    data object Wallet : Screen

    /** App settings: environment, escrow, DNS, toggles, permissions. */
    @Serializable
    data object Settings : Screen
}
