package network.sentinel.dvpn.core.sentinel

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.sentinel.environment.Environments
import org.junit.Test

/** Registry tests for the environment catalog. */
class EnvironmentsTest {

    @Test
    fun `devnet has exact program and mint addresses`() {
        val devnet = Environments.DEVNET
        assertThat(devnet.programId.toBase58())
            .isEqualTo("J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs")
        assertThat(devnet.mint.toBase58())
            .isEqualTo("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa")
        assertThat(devnet.rpcUrl).isEqualTo("https://api.devnet.solana.com")
        assertThat(devnet.currencySymbol).isEqualTo("DVPN")
        assertThat(devnet.isDevnet).isTrue()
    }

    @Test
    fun `byId resolves devnet`() {
        assertThat(Environments.byId("devnet")).isEqualTo(Environments.DEVNET)
    }

    @Test
    fun `byId falls back to devnet for unknown ids`() {
        assertThat(Environments.byId("mainnet")).isEqualTo(Environments.DEVNET)
        assertThat(Environments.byId("")).isEqualTo(Environments.DEVNET)
    }

    @Test
    fun `all contains only devnet until mainnet is published`() {
        assertThat(Environments.all()).containsExactly(Environments.DEVNET)
    }
}
