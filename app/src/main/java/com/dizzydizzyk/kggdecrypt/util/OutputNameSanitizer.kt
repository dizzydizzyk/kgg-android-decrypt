package com.dizzydizzyk.kggdecrypt.util

object OutputNameSanitizer {
    private const val MAX_STEM_UTF8_BYTES = 180
    private val WINDOWS_DEVICE_PATTERN = Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?$")
    private val SAFE_EXT_PATTERN = Regex("[a-z0-9]+")

    fun cleanExtension(rawExt: String): String =
        rawExt.removePrefix(".").lowercase().also { cleaned ->
            require(SAFE_EXT_PATTERN.matches(cleaned)) { "非法输出格式: $rawExt" }
        }

    fun formatOutputName(stem: String, rawExt: String, duplicateIndex: Int = 0): String {
        val ordinalSuffix = if (duplicateIndex == 0) "" else " ($duplicateIndex)"
        return "${cleanBaseName(stem)}$ordinalSuffix.${cleanExtension(rawExt)}"
    }

    fun cleanBaseName(rawStem: String): String {
        var cleaned = buildString(rawStem.length) {
            for (ch in rawStem) {
                when {
                    ch.code < 0x20 -> append('_')
                    ch in "<>:\"/\\|?*" -> append('_')
                    else -> append(ch)
                }
            }
        }.trimEnd(' ', '.')

        if (cleaned.isEmpty()) return "Unknown"
        if (WINDOWS_DEVICE_PATTERN.matches(cleaned)) cleaned = "_$cleaned"

        cleaned = clampUtf8Length(cleaned, MAX_STEM_UTF8_BYTES).trimEnd(' ', '.')
        return cleaned.ifEmpty { "Unknown" }
    }

    private fun clampUtf8Length(text: String, maxBytes: Int): String {
        var usedBytes = 0
        var cursor = 0
        val out = StringBuilder(text.length)
        while (cursor < text.length) {
            val charSpan = if (
                text[cursor].isHighSurrogate() &&
                cursor + 1 < text.length &&
                text[cursor + 1].isLowSurrogate()
            ) 2 else 1
            val cluster = text.substring(cursor, cursor + charSpan)
            val clusterBytes = cluster.encodeToByteArray().size
            if (usedBytes + clusterBytes > maxBytes) break
            out.append(cluster)
            usedBytes += clusterBytes
            cursor += charSpan
        }
        return out.toString()
    }

    fun stripLastExtension(fileName: String): String {
        val compoundSuffixes = arrayOf(".kgg.flac", ".kgg.ogg", ".kgg.mp3")
        for (compoundSuffix in compoundSuffixes) {
            if (fileName.length > compoundSuffix.length && fileName.endsWith(compoundSuffix, ignoreCase = true)) {
                return fileName.substring(0, fileName.length - compoundSuffix.length)
            }
        }
        val dotIndex = fileName.lastIndexOf('.')
        return if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
    }
}
