package com.arflix.tv.util

/**
 * Parses actual video resolution tags from stream metadata without letting
 * provider names like "4KHDHub" falsely classify lower-resolution streams as 4K.
 */
object StreamQualityParser {
    // Use non-alphanumeric boundaries instead of \b so underscore-separated release
    // names match while substrings like "4KHDHub" never match "4K".
    private val RES_2160_REGEX = Regex("(?<![A-Za-z0-9])2160[pPiI]?(?![A-Za-z0-9])")
    private val RES_1440_REGEX = Regex("(?<![A-Za-z0-9])1440[pPiI]?(?![A-Za-z0-9])")
    private val RES_1080_REGEX = Regex("(?<![A-Za-z0-9])1080[pPiI]?(?![A-Za-z0-9])")
    private val RES_720_REGEX = Regex("(?<![A-Za-z0-9])720[pPiI]?(?![A-Za-z0-9])")
    private val RES_480_REGEX = Regex("(?<![A-Za-z0-9])480[pPiI]?(?![A-Za-z0-9])")
    private val RES_360_REGEX = Regex("(?<![A-Za-z0-9])360[pPiI]?(?![A-Za-z0-9])")
    private val TOKEN_4K_REGEX = Regex("(?<![A-Za-z0-9])(4k|uhd)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)

    /**
     * Extracts a canonical resolution label ("4K", "1440p", "1080p", "720p", "480p", "360p")
     * from [text], or null if no real resolution token is present.
     *
     * Explicit pixel heights (1080p, 720p, 480p, ...) take precedence over generic
     * "4K"/"UHD" tokens so strings like "4KHDHub · 1080p" or "4K Movies - 720p"
     * resolve to their true resolution.
     */
    fun parseResolutionOrNull(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return parseExplicitPixelResolutionOrNull(text)
            ?: if (TOKEN_4K_REGEX.containsMatchIn(text)) "4K" else null
    }

    /**
     * Resolves a canonical resolution from ordered candidate fields (most specific first,
     * e.g. filename, title/source, description, pre-parsed quality).
     *
     * Checks explicit pixel heights across all candidates before falling back to
     * standalone "4K"/"UHD" tokens so a mis-tagged quality or provider name never
     * overrides an explicit "1080p"/"720p"/"480p" tag in another field.
     */
    fun parseResolutionFromCandidates(vararg candidates: String?): String? {
        for (candidate in candidates) {
            parseExplicitPixelResolutionOrNull(candidate)?.let { return it }
        }
        for (candidate in candidates) {
            if (!candidate.isNullOrBlank() && TOKEN_4K_REGEX.containsMatchIn(candidate)) {
                return "4K"
            }
        }
        return null
    }

    private fun parseExplicitPixelResolutionOrNull(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return when {
            RES_2160_REGEX.containsMatchIn(text) -> "4K"
            RES_1440_REGEX.containsMatchIn(text) -> "1440p"
            RES_1080_REGEX.containsMatchIn(text) -> "1080p"
            RES_720_REGEX.containsMatchIn(text) -> "720p"
            RES_480_REGEX.containsMatchIn(text) -> "480p"
            RES_360_REGEX.containsMatchIn(text) -> "360p"
            else -> null
        }
    }

    fun is4K(text: String?): Boolean = parseResolutionOrNull(text) == "4K"

    fun score(quality: String?): Int = when (parseResolutionOrNull(quality)) {
        "4K" -> 4
        "1440p" -> 3
        "1080p" -> 3
        "720p" -> 2
        "480p" -> 1
        "360p" -> 1
        else -> 0
    }
}
