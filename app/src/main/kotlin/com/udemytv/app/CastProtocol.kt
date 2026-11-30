package com.udemytv.app

import java.security.SecureRandom

/**
 * Shared command parsing, URL extraction, and channel helpers for Local Wi-Fi,
 * ntfy.sh Cloud Relay, and Android Intent casting.
 */
object CastProtocol {

    const val RELAY_BASE_URL = "https://ntfy.sh"
    const val GITHUB_PAGES_CAST_URL = "https://rakeshbade.github.io/udemy-tv/"

    private val ALLOWED_ACTIONS = setOf("play_pause", "play", "pause", "ff", "rw", "fullscreen", "reload")
    private val URL_IN_TEXT_RE = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val CHANNEL_RE = Regex("""^utv-[0-9a-f]{16}$""")

    sealed class CastCommand {
        data class OpenUrl(
            val url: String,
            val autoPlay: Boolean = true,
            val fullscreen: Boolean = true
        ) : CastCommand()

        data class RemoteAction(val action: String) : CastCommand()
    }

    fun generateChannelId(): String {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return "utv-$hex"
    }

    fun isValidChannelId(channelId: String?): Boolean {
        return !channelId.isNullOrBlank() && CHANNEL_RE.matches(channelId.trim())
    }

    fun buildRemoteCastUrl(channelId: String): String = "$GITHUB_PAGES_CAST_URL#$channelId"

    fun buildRelayStreamUrl(channelId: String): String = "$RELAY_BASE_URL/$channelId/json"

    fun parsePayload(raw: String?): CastCommand? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.startsWith("{")) {
            val map = try {
                AppUpdater.JsonLite.parse(trimmed) as? Map<*, *>
            } catch (_: Throwable) {
                null
            } ?: return null

            val url = (map["url"] as? String)?.trim()
            if (!url.isNullOrEmpty() && NavigationPolicy.classifyUrl(url) == NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW) {
                val autoPlay = map["autoPlay"] as? Boolean ?: true
                val fullscreen = map["fullscreen"] as? Boolean ?: true
                return CastCommand.OpenUrl(url, autoPlay = autoPlay, fullscreen = fullscreen)
            }

            val action = (map["action"] as? String)?.trim()?.lowercase()
            if (action != null && action in ALLOWED_ACTIONS) {
                return CastCommand.RemoteAction(action)
            }
            return null
        }

        if (NavigationPolicy.classifyUrl(trimmed) == NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW) {
            return CastCommand.OpenUrl(trimmed)
        }
        return null
    }

    fun parseNtfyEventLine(jsonLine: String): CastCommand? {
        val trimmed = jsonLine.trim()
        if (!trimmed.startsWith("{")) return null
        val map = try {
            AppUpdater.JsonLite.parse(trimmed) as? Map<*, *>
        } catch (_: Throwable) {
            null
        } ?: return null
        if (map["event"] != "message") return null
        val message = map["message"] as? String ?: return null
        return parsePayload(message)
    }

    fun extractFirstWebUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = URL_IN_TEXT_RE.find(text) ?: return null
        val candidate = match.value.trimEnd('.', ',', ';', ')', ']')
        return candidate.takeIf {
            NavigationPolicy.classifyUrl(it) == NavigationPolicy.UrlAction.LOAD_IN_WEBVIEW
        }
    }
}
