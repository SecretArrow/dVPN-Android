package network.sentinel.dvpn.core.sentinel.environment

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Pins the Devnet environment configuration: the 6-decimals Token-2022 mint
 * (the direct cause of the "DVPN balance reads zero" bug) and the
 * cluster-aware Solscan explorer URL.
 */
class EnvironmentsTest {

    private val devnet = Environments.DEVNET

    @Test
    fun `devnet mint is the Token-2022 test token`() {
        assertThat(devnet.mint.toBase58())
            .isEqualTo("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa")
    }

    @Test
    fun `devnet decimals are six`() {
        // 1 DVPN = 1_000_000 base units on this mint.
        assertThat(devnet.decimals).isEqualTo(6)
        assertThat(devnet.baseUnitsPerToken).isEqualTo(1_000_000uL)
    }

    @Test
    fun `explorer url targets solscan devnet cluster`() {
        // Without ?cluster=devnet, Solscan shows an empty mainnet page.
        assertThat(devnet.explorerAddressUrl)
            .isEqualTo("https://solscan.io/account/%s?cluster=devnet")
        val address = devnet.explorerAddressUrl.format(devnet.mint.toBase58())
        assertThat(address)
            .isEqualTo(
                "https://solscan.io/account/" +
                    "Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa?cluster=devnet",
            )
    }

    @Test
    fun `byId falls back to devnet for unknown ids`() {
        assertThat(Environments.byId("mainnet").id).isEqualTo("devnet")
        assertThat(Environments.byId("devnet").id).isEqualTo("devnet")
    }
}
