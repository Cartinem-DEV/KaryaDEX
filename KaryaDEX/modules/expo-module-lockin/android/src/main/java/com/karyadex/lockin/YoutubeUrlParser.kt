package com.karyadex.lockin

import java.util.Locale

data class YoutubeParseResult(
    val channelId: String?,
    val channelName: String?,
    val isValid: Boolean
)

object YoutubeUrlParser {
    private fun formatName(raw: String): String {
        return raw.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
        }
    }

    fun parse(url: String): YoutubeParseResult {
        if (url.isBlank()) {
            return YoutubeParseResult(null, null, false)
        }

        val trimmed = url.trim()
        val lower = trimmed.lowercase(Locale.US)

        // Handle @handle format - youtube.com/@handle
        val handleRegex = Regex("@([a-zA-Z0-9._-]+)")
        val handleMatch = handleRegex.find(lower)
        if (handleMatch != null) {
            val handle = handleMatch.groupValues[1]
            return YoutubeParseResult(
                channelId = handle,
                channelName = formatName(handle),
                isValid = true
            )
        }

        // Handle query parameter ?handle=...
        val handleParamRegex = Regex("[?&]handle=([^&\\s]+)")
        val handleParamMatch = handleParamRegex.find(lower)
        if (handleParamMatch != null) {
            val handle = handleParamMatch.groupValues[1].trimStart('@')
            return YoutubeParseResult(
                channelId = handle,
                channelName = formatName(handle),
                isValid = true
            )
        }

        // Channel ID format - youtube.com/channel/UC...
        val channelIdRegex = Regex("channel/([a-zA-Z0-9_-]{22})", RegexOption.IGNORE_CASE)
        val channelIdMatch = channelIdRegex.find(trimmed)
        if (channelIdMatch != null) {
            val channelId = channelIdMatch.groupValues[1]
            return YoutubeParseResult(
                channelId = channelId,
                channelName = "YouTube Channel",
                isValid = true
            )
        }

        // Vanity channel URL - youtube.com/c/...
        val cVanityRegex = Regex("/c/([a-zA-Z0-9_-]+)")
        val cVanityMatch = cVanityRegex.find(lower)
        if (cVanityMatch != null) {
            val vanity = cVanityMatch.groupValues[1]
            return YoutubeParseResult(
                channelId = vanity,
                channelName = formatName(vanity),
                isValid = true
            )
        }

        // Short URL - youtu.be/...
        val shortUrlRegex = Regex("youtu\\.be/([a-zA-Z0-9_-]{11})", RegexOption.IGNORE_CASE)
        val shortUrlMatch = shortUrlRegex.find(trimmed)
        if (shortUrlMatch != null) {
            val videoId = shortUrlMatch.groupValues[1]
            return YoutubeParseResult(
                channelId = videoId,
                channelName = "YouTube Video",
                isValid = true
            )
        }

        // User URL - youtube.com/user/...
        val userRegex = Regex("/user/([a-zA-Z0-9_-]+)")
        val userMatch = userRegex.find(lower)
        if (userMatch != null) {
            val username = userMatch.groupValues[1]
            return YoutubeParseResult(
                channelId = username,
                channelName = formatName(username),
                isValid = true
            )
        }

        return YoutubeParseResult(null, null, false)
    }
}
