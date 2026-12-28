package com.novavpn.app.data

/**
 * Lightweight, zero-asset helper that converts an ISO 3166-1 alpha-2 country code
 * (e.g., "JP", "SG", "US") into its Unicode flag emoji.
 */
object CountryFlags {
    fun toEmoji(countryCode: String?): String {
        if (countryCode.isNullOrBlank() || countryCode.length != 2) return "🌐"
        val upper = countryCode.uppercase()
        val first = upper[0]
        val second = upper[1]
        if (first !in 'A'..'Z' || second !in 'A'..'Z') return "🌐"
        val flagOffset = 0x1F1E6
        val firstChar = Character.toChars(flagOffset + (first - 'A'))
        val secondChar = Character.toChars(flagOffset + (second - 'A'))
        return String(firstChar) + String(secondChar)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format("%.2f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }

    fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec)}/s"
}
