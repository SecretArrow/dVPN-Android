package network.sentinel.dvpn.app.ui.common.util

/**
 * Maps a 2-letter ISO 3166-1 alpha-2 country code to its regional-indicator
 * flag emoji ("US" -> "🇺🇸").
 *
 * Unknown, missing or malformed codes (e.g. "XY", "", "usa") fall back to
 * the plain white flag "🏳" — a neutral, deliberate fallback documented in
 * docs/agents/09-ui-notes.md — so a misbehaving on-chain `country` field can
 * never render as tofu boxes.
 */
object CountryFlags {

    const val UNKNOWN_FLAG: String = "🏳"

    fun flag(isoCountry: String?): String {
        val code = isoCountry?.trim()?.uppercase() ?: return UNKNOWN_FLAG
        if (code.length != 2) return UNKNOWN_FLAG
        val a = code[0]
        val b = code[1]
        if (a !in 'A'..'Z' || b !in 'A'..'Z') return UNKNOWN_FLAG
        val sb = StringBuilder(4)
        sb.append(regionalIndicator(a))
        sb.append(regionalIndicator(b))
        return sb.toString()
    }

    private fun regionalIndicator(letter: Char): String {
        // 'A' (0x41) -> U+1F1E6, ..., 'Z' -> U+1F1FF.
        val offset = letter - 'A'
        return StringBuilder(2)
            .append(Character.highSurrogate(0x1F1E6 + offset))
            .append(Character.lowSurrogate(0x1F1E6 + offset))
            .toString()
    }
}
