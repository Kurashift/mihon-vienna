package tachiyomi.data.release

import android.os.Build
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.serialization.json.Json
import okhttp3.Request
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService

class ReleaseServiceImpl(
    private val networkService: NetworkHelper,
    private val json: Json,
) : ReleaseService {

    override suspend fun latest(arguments: GetApplicationRelease.Arguments): Release? {
        val response = networkService.client
            .newCall(GET("https://api.github.com/repos/${arguments.repository}/releases/latest"))
            .await()

        if (response.code == 403 || response.code == 429) {
            response.close()
            return fetchLatestViaWebFallback(arguments)
        }
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw HttpException(code)
        }

        val release = with(json) {
            response.parseAs<GithubRelease>()
        }

        val asset = getDownloadAsset(release = release, isFoss = arguments.isFoss) ?: return null

        return Release(
            version = release.version,
            info = formatReleaseInfo(release.info),
            releaseLink = release.releaseLink,
            downloadLink = asset.downloadLink,
            // GitHub reports `sha256:<hex>`; anything else (or nothing) means the build cannot be
            // verified, and the installer falls back to asking the reader to download it manually.
            sha256 = asset.digest
                ?.takeIf { it.startsWith(SHA256_PREFIX) }
                ?.removePrefix(SHA256_PREFIX)
                ?.lowercase(),
            sizeBytes = asset.size,
        )
    }

    /**
     * Fallback when unauthenticated `api.github.com` hits the 60 req/hr per-IP rate limit
     * (HTTP 403/429, common on shared proxy nodes): resolve the latest tag via the non-API
     * `/releases/latest` 302 redirect, read `SHA256SUMS` for exact APK names and digests,
     * and load release notes from `raw.githubusercontent.com`.
     */
    private suspend fun fetchLatestViaWebFallback(arguments: GetApplicationRelease.Arguments): Release? {
        val noRedirectClient = networkService.client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        val tag = noRedirectClient
            .newCall(GET("https://github.com/${arguments.repository}/releases/latest"))
            .await()
            .use { resp ->
                if (resp.code == 404) return null
                val location = resp.header("Location") ?: throw HttpException(resp.code)
                extractTagFromReleaseLocation(location)
            } ?: return null

        val sumsText = networkService.client
            .newCall(GET("https://github.com/${arguments.repository}/releases/download/$tag/SHA256SUMS"))
            .awaitSuccess()
            .use { it.body.string() }

        val picked = pickFallbackAsset(
            entries = parseSha256Sums(sumsText),
            supportedAbis = Build.SUPPORTED_ABIS,
            isFoss = arguments.isFoss,
        ) ?: return null

        val downloadLink = "https://github.com/${arguments.repository}/releases/download/$tag/${picked.name}"
        val releaseLink = "https://github.com/${arguments.repository}/releases/tag/$tag"

        val rawInfo = runCatching {
            listOf("main", tag).firstNotNullOfOrNull { ref ->
                networkService.client
                    .newCall(
                        GET("https://raw.githubusercontent.com/${arguments.repository}/$ref/docs/release-post-$tag.md"),
                    )
                    .await()
                    .use { resp ->
                        if (resp.isSuccessful) {
                            stripMarkdownH1Heading(resp.body.string()).takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                    }
            } ?: ""
        }.getOrDefault("")

        val sizeBytes = runCatching {
            networkService.client
                .newCall(Request.Builder().url(downloadLink).head().build())
                .await()
                .use { resp ->
                    if (resp.isSuccessful) {
                        resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
                    } else {
                        0L
                    }
                }
        }.getOrDefault(0L)

        return Release(
            version = tag,
            info = formatReleaseInfo(rawInfo),
            releaseLink = releaseLink,
            downloadLink = downloadLink,
            sha256 = picked.sha256,
            sizeBytes = sizeBytes,
        )
    }

    private fun formatReleaseInfo(raw: String): String {
        return raw.substringBeforeLast("<!-->").replace(gitHubUsernameMentionRegex) { mention ->
            "[${mention.value}](https://github.com/${mention.value.substring(1)})"
        }
    }

    private fun getDownloadAsset(release: GithubRelease, isFoss: Boolean): GitHubAsset? {
        val map = release.assets.associateBy { asset ->
            BUILD_TYPES.find { "-$it" in asset.name }
        }

        return if (!isFoss) {
            map[Build.SUPPORTED_ABIS[0]] ?: map[null]
        } else {
            map[FOSS]
        }
    }

    data class FallbackAsset(
        val name: String,
        val sha256: String,
    )

    companion object {
        private const val FOSS = "foss"
        private const val SHA256_PREFIX = "sha256:"
        private val BUILD_TYPES = listOf(FOSS, "arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        private val SHA256_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})\s+\*?(\S+)$""")

        fun extractTagFromReleaseLocation(location: String): String? {
            val idx = location.indexOf("/releases/tag/")
            if (idx < 0) return null
            val tag = location.substring(idx + "/releases/tag/".length)
                .substringBefore('?')
                .substringBefore('#')
                .trim()
                .trimEnd('/')
            if (tag.isEmpty() || '/' in tag || ".." in tag) return null
            return tag
        }

        fun parseSha256Sums(text: String): List<FallbackAsset> {
            return text.lineSequence()
                .mapNotNull { line ->
                    val match = SHA256_LINE_REGEX.matchEntire(line.trim()) ?: return@mapNotNull null
                    val sha = match.groupValues[1].lowercase()
                    val name = match.groupValues[2].substringAfterLast('/').substringAfterLast('\\')
                    if (!name.endsWith(".apk", ignoreCase = true)) return@mapNotNull null
                    FallbackAsset(name = name, sha256 = sha)
                }
                .toList()
        }

        fun pickFallbackAsset(
            entries: List<FallbackAsset>,
            supportedAbis: Array<String>,
            isFoss: Boolean,
        ): FallbackAsset? {
            val map = entries.associateBy { asset ->
                BUILD_TYPES.find { "-$it" in asset.name }
            }
            if (isFoss) return map[FOSS]
            for (abi in supportedAbis) {
                map[abi]?.let { return it }
            }
            return map[null]
        }

        fun stripMarkdownH1Heading(raw: String): String {
            val lines = raw.removePrefix("\uFEFF").lines()
            if (lines.isEmpty()) return ""
            var start = 0
            if (lines[0].trimStart().startsWith("# ")) {
                start = 1
                while (start < lines.size && lines[start].isBlank()) {
                    start++
                }
            }
            return lines.subList(start, lines.size).joinToString("\n").trim()
        }

        /**
         * Regular expression that matches a mention to a valid GitHub username, like it's
         * done in GitHub Flavored Markdown. It follows these constraints:
         *
         * - Alphanumeric with single hyphens (no consecutive hyphens)
         * - Cannot begin or end with a hyphen
         * - Max length of 39 characters
         *
         * Reference: https://stackoverflow.com/a/30281147
         */
        private val gitHubUsernameMentionRegex = """\B@([a-z0-9](?:-(?=[a-z0-9])|[a-z0-9]){0,38}(?<=[a-z0-9]))"""
            .toRegex(RegexOption.IGNORE_CASE)
    }
}
