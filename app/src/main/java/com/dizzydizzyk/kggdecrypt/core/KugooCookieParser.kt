package com.dizzydizzyk.kggdecrypt.core

data class ExtractedWebSession(
    val accountId: String,
    val authToken: String,
    val mid: String? = null,
    val dfid: String? = null,
)

/**
 * Parses Kugou web cookies to extract `KugooID` and `t` from the `Kugoo` cookie variable,
 * along with optional `kg_mid` and `kg_dfid` cookies when present.
 */
object KugooCookieParser {
    fun parseCookieHeader(cookieHeader: String?): ExtractedWebSession? {
        if (cookieHeader.isNullOrBlank()) return null

        val topLevel = LinkedHashMap<String, String>()
        for (segment in cookieHeader.split(';')) {
            val trimmed = segment.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val name = trimmed.substring(0, eq).trim()
            val rawVal = trimmed.substring(eq + 1).trim().removeSurrounding("\"")
            topLevel[name] = rawVal
        }

        val kugooRaw = topLevel["Kugoo"]
            ?: topLevel.entries.firstOrNull { it.key.equals("Kugoo", ignoreCase = true) }?.value
            ?: return null

        val fields = parseKugooValue(kugooRaw)
        val accountId = fields["KugooID"]?.trim().orEmpty()
        val authToken = fields["t"]?.trim().orEmpty()
        if (accountId.isEmpty() || authToken.isEmpty()) return null

        val mid = topLevel["kg_mid"]?.trim()?.takeIf { it.isNotEmpty() && it != "-" }
        val dfid = topLevel["kg_dfid"]?.trim()?.takeIf { it.isNotEmpty() && it != "-" }

        return ExtractedWebSession(
            accountId = accountId,
            authToken = authToken,
            mid = mid,
            dfid = dfid,
        )
    }

    internal fun parseKugooValue(rawValue: String): Map<String, String> {
        val normalized = if ('&' !in rawValue && "%26" in rawValue) {
            decodeSafePercentPairs(rawValue)
        } else {
            rawValue
        }

        val pairs = LinkedHashMap<String, String>()
        for (part in normalized.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            pairs[key] = value
        }
        return pairs
    }

    /** Decodes `%26` / `%3D` etc. without failing on JS `%uXXXX` sequences. */
    private fun decodeSafePercentPairs(input: String): String {
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i] == '%' && i + 2 < input.length && input[i + 1] != 'u' && input[i + 1] != 'U') {
                val hi = input[i + 1].digitToIntOrNull(16)
                val lo = input[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.append(((hi shl 4) or lo).toChar())
                    i += 3
                    continue
                }
            }
            out.append(input[i])
            i++
        }
        return out.toString()
    }
}
