package com.udemytv.app

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks GitHub Releases for rakeshbade/udemy-tv and downloads verified APK updates.
 */
object AppUpdater {

    const val GITHUB_OWNER = "rakeshbade"
    const val GITHUB_REPO = "udemy-tv"
    const val RELEASES_API_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=20"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val USER_AGENT = "UdemyTV-Updater/1.0"
    private val SEMVER_RE = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)(?:[-+].*)?$")
    private val STRICT_RELEASE_SEMVER_RE = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)$")

    data class SemVer(val major: Int, val minor: Int, val patch: Int) : Comparable<SemVer> {
        override fun compareTo(other: SemVer): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            return patch.compareTo(other.patch)
        }

        override fun toString(): String = "$major.$minor.$patch"
    }

    data class ReleaseInfo(
        val tagName: String,
        val versionName: String,
        val semVer: SemVer,
        val apkUrl: String,
        val apkName: String,
        val apkSizeBytes: Long,
        val releaseNotes: String
    )

    sealed class CheckResult {
        data class UpdateAvailable(val currentVersion: String, val release: ReleaseInfo) : CheckResult()
        data class UpToDate(val currentVersion: String, val latestVersion: String?) : CheckResult()
    }

    fun parseSemVer(raw: String?, allowSuffix: Boolean = false): SemVer? {
        if (raw.isNullOrBlank()) return null
        val regex = if (allowSuffix) SEMVER_RE else STRICT_RELEASE_SEMVER_RE
        val match = regex.matchEntire(raw.trim()) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        return SemVer(major, minor, patch)
    }

    fun checkLatestRelease(currentVersion: String): CheckResult {
        val json = fetchText(RELEASES_API_URL)
        return evaluateUpdate(currentVersion, json)
    }

    fun evaluateUpdate(currentVersion: String, releasesJson: String): CheckResult {
        val latest = selectLatestRelease(releasesJson)
            ?: return CheckResult.UpToDate(currentVersion, null)
        val currentSemVer = parseSemVer(currentVersion, allowSuffix = true)
        return if (currentSemVer == null || latest.semVer > currentSemVer) {
            CheckResult.UpdateAvailable(currentVersion, latest)
        } else {
            CheckResult.UpToDate(currentVersion, latest.versionName)
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun selectLatestRelease(releasesJson: String): ReleaseInfo? {
        val root = JsonLite.parse(releasesJson) as? List<*> ?: return null
        var best: ReleaseInfo? = null

        for (entry in root) {
            val rel = entry as? Map<String, Any?> ?: continue
            if (rel["draft"] == true || rel["prerelease"] == true) continue

            val tagName = (rel["tag_name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val semVer = parseSemVer(tagName, allowSuffix = false) ?: continue
            val assets = rel["assets"] as? List<*> ?: continue
            val apkAsset = pickApkAsset(assets, tagName) ?: continue

            val candidate = ReleaseInfo(
                tagName = tagName,
                versionName = semVer.toString(),
                semVer = semVer,
                apkUrl = apkAsset.first,
                apkName = apkAsset.second,
                apkSizeBytes = apkAsset.third,
                releaseNotes = ((rel["body"] as? String) ?: "").trim()
            )
            if (best == null || candidate.semVer > best.semVer) {
                best = candidate
            }
        }
        return best
    }

    @Suppress("UNCHECKED_CAST")
    private fun pickApkAsset(assets: List<*>, tagName: String): Triple<String, String, Long>? {
        val candidates = mutableListOf<Triple<String, String, Long>>()
        for (rawAsset in assets) {
            val asset = rawAsset as? Map<String, Any?> ?: continue
            val name = (asset["name"] as? String)?.trim() ?: continue
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = (asset["browser_download_url"] as? String)?.trim()
                ?.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: continue
            val size = (asset["size"] as? Number)?.toLong() ?: -1L
            candidates.add(Triple(url, name, size))
        }
        if (candidates.isEmpty()) return null

        val taggedName = "udemy-tv-$tagName.apk"
        return candidates.firstOrNull { it.second.equals(taggedName, ignoreCase = true) }
            ?: candidates.firstOrNull { it.second.equals("udemy-tv.apk", ignoreCase = true) }
            ?: candidates.first()
    }

    fun isValidApkHeader(headerBytes: ByteArray): Boolean {
        return headerBytes.size >= 4 &&
            headerBytes[0] == 0x50.toByte() &&
            headerBytes[1] == 0x4B.toByte() &&
            headerBytes[2] == 0x03.toByte() &&
            headerBytes[3] == 0x04.toByte()
    }

    fun downloadApk(
        release: ReleaseInfo,
        updatesDir: File,
        isCancelled: () -> Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File {
        updatesDir.mkdirs()
        updatesDir.listFiles()?.forEach { old ->
            if (old.isFile) old.delete()
        }

        val tempFile = File(updatesDir, "udemy-tv-update.apk.tmp")
        val targetFile = File(updatesDir, "udemy-tv-update.apk")
        val conn = openFollowingRedirects(release.apkUrl, accept = "application/octet-stream")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Download failed with HTTP $code")
            }

            val headerTotal = conn.contentLength.toLong().takeIf { it > 0L } ?: -1L
            val totalBytes = if (headerTotal > 0L) headerTotal else release.apkSizeBytes
            var downloaded = 0L

            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        if (isCancelled()) {
                            throw IOException("Download cancelled")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, totalBytes)
                    }
                    output.flush()
                }
            }

            if (downloaded <= 0L) {
                throw IOException("Downloaded file is empty")
            }
            if (totalBytes > 0L && downloaded != totalBytes) {
                throw IOException("Incomplete download ($downloaded of $totalBytes bytes)")
            }

            val magic = ByteArray(4)
            val magicRead = tempFile.inputStream().use { it.read(magic) }
            if (magicRead < 4 || !isValidApkHeader(magic)) {
                throw IOException("Downloaded file is not a valid APK package")
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                throw IOException("Could not finalize downloaded APK file")
            }
            return targetFile
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchText(urlString: String): String {
        val conn = openFollowingRedirects(urlString, accept = "application/vnd.github+json")
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IOException("GitHub API returned HTTP $code")
            }
            body
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(urlString: String, accept: String): HttpURLConnection {
        var currentUrl = URL(urlString)
        for (hop in 0..MAX_REDIRECTS) {
            val conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", USER_AGENT)
                if (currentUrl.host.equals("api.github.com", ignoreCase = true)) {
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
            }
            val code = conn.responseCode
            val isRedirect = code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            if (!isRedirect) {
                return conn
            }
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location.isNullOrBlank()) {
                throw IOException("Redirect response missing Location header")
            }
            currentUrl = URL(currentUrl, location)
            if (!currentUrl.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Refused non-HTTPS redirect")
            }
        }
        throw IOException("Too many redirects")
    }

    /**
     * Minimal pure-Kotlin JSON parser so GitHub release parsing works identically in
     * Android runtime and JVM unit tests without mocking org.json.
     */
    internal object JsonLite {
        fun parse(text: String): Any? {
            val parser = Parser(text)
            val result = parser.parseValue()
            parser.skipWhitespace()
            return result
        }

        private class Parser(private val src: String) {
            private var pos = 0

            fun parseValue(): Any? {
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
                return when (val ch = src[pos]) {
                    '{' -> parseObject()
                    '[' -> parseArray()
                    '"' -> parseString()
                    't' -> parseLiteral("true", true)
                    'f' -> parseLiteral("false", false)
                    'n' -> parseLiteral("null", null)
                    '-', in '0'..'9' -> parseNumber()
                    else -> throw IllegalArgumentException("Unexpected character '$ch' at $pos")
                }
            }

            fun skipWhitespace() {
                while (pos < src.length && src[pos].isWhitespace()) {
                    pos++
                }
            }

            private fun parseObject(): Map<String, Any?> {
                pos++ // '{'
                val map = LinkedHashMap<String, Any?>()
                skipWhitespace()
                if (pos < src.length && src[pos] == '}') {
                    pos++
                    return map
                }
                while (true) {
                    skipWhitespace()
                    if (pos >= src.length || src[pos] != '"') {
                        throw IllegalArgumentException("Expected string key at $pos")
                    }
                    val key = parseString()
                    skipWhitespace()
                    if (pos >= src.length || src[pos] != ':') {
                        throw IllegalArgumentException("Expected ':' at $pos")
                    }
                    pos++
                    map[key] = parseValue()
                    skipWhitespace()
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated object")
                    when (src[pos++]) {
                        ',' -> continue
                        '}' -> return map
                        else -> throw IllegalArgumentException("Expected ',' or '}' at ${pos - 1}")
                    }
                }
            }

            private fun parseArray(): List<Any?> {
                pos++ // '['
                val list = ArrayList<Any?>()
                skipWhitespace()
                if (pos < src.length && src[pos] == ']') {
                    pos++
                    return list
                }
                while (true) {
                    list.add(parseValue())
                    skipWhitespace()
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated array")
                    when (src[pos++]) {
                        ',' -> continue
                        ']' -> return list
                        else -> throw IllegalArgumentException("Expected ',' or ']' at ${pos - 1}")
                    }
                }
            }

            private fun parseString(): String {
                pos++ // '"'
                val sb = StringBuilder()
                while (pos < src.length) {
                    val ch = src[pos++]
                    when (ch) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                            when (val esc = src[pos++]) {
                                '"', '\\', '/' -> sb.append(esc)
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (pos + 4 > src.length) {
                                        throw IllegalArgumentException("Invalid unicode escape")
                                    }
                                    val code = src.substring(pos, pos + 4).toInt(16)
                                    sb.append(code.toChar())
                                    pos += 4
                                }
                                else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                            }
                        }
                        else -> sb.append(ch)
                    }
                }
                throw IllegalArgumentException("Unterminated string")
            }

            private fun parseLiteral(literal: String, value: Any?): Any? {
                if (!src.startsWith(literal, pos)) {
                    throw IllegalArgumentException("Expected '$literal' at $pos")
                }
                pos += literal.length
                return value
            }

            private fun parseNumber(): Number {
                val start = pos
                if (src[pos] == '-') pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
                var isFloat = false
                if (pos < src.length && src[pos] == '.') {
                    isFloat = true
                    pos++
                    while (pos < src.length && src[pos] in '0'..'9') pos++
                }
                if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                    isFloat = true
                    pos++
                    if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                    while (pos < src.length && src[pos] in '0'..'9') pos++
                }
                val numStr = src.substring(start, pos)
                return if (isFloat) numStr.toDouble() else numStr.toLong()
            }
        }
    }
}
