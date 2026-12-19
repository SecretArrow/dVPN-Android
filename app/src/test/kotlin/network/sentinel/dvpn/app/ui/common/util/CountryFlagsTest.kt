package network.sentinel.dvpn.app.ui.common.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Country flag emoji mapping tests. Unknown/malformed ISO codes fall back
 * to the plain white flag "🏳" (documented decision, see
 * docs/agents/09-ui-notes.md) so bad on-chain data never renders tofu.
 */
class CountryFlagsTest {

    @Test
    fun `US maps to US flag`() {
        assertThat(CountryFlags.flag("US")).isEqualTo("🇺🇸")
    }

    @Test
    fun `DE maps to German flag`() {
        assertThat(CountryFlags.flag("DE")).isEqualTo("🇩🇪")
    }

    @Test
    fun `JP maps to Japanese flag`() {
        assertThat(CountryFlags.flag("JP")).isEqualTo("🇯🇵")
    }

    @Test
    fun `BR maps to Brazilian flag`() {
        assertThat(CountryFlags.flag("BR")).isEqualTo("🇧🇷")
    }

    @Test
    fun `lowercase input is uppercased`() {
        assertThat(CountryFlags.flag("us")).isEqualTo("🇺🇸")
        assertThat(CountryFlags.flag("de")).isEqualTo("🇩🇪")
    }

    @Test
    fun `whitespace is trimmed`() {
        assertThat(CountryFlags.flag(" US ")).isEqualTo("🇺🇸")
    }

    @Test
    fun `unknown ISO code falls back to white flag`() {
        assertThat(CountryFlags.flag("XY")).isEqualTo("🏳")
    }

    @Test
    fun `three letter code falls back`() {
        assertThat(CountryFlags.flag("USA")).isEqualTo("🏳")
    }

    @Test
    fun `empty and null fall back`() {
        assertThat(CountryFlags.flag("")).isEqualTo("🏳")
        assertThat(CountryFlags.flag(null)).isEqualTo("🏳")
    }

    @Test
    fun `non letters fall back`() {
        assertThat(CountryFlags.flag("1A")).isEqualTo("🏳")
        assertThat(CountryFlags.flag("U$")).isEqualTo("🏳")
    }

    @Test
    fun `flag output is exactly two code points`() {
        val flag = CountryFlags.flag("FR")
        assertThat(flag.codePointCount(0, flag.length)).isEqualTo(2)
        assertThat(flag).isEqualTo("🇫🇷")
    }
}
