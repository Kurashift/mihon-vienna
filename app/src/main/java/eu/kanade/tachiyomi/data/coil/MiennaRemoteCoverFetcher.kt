package eu.kanade.tachiyomi.data.coil

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import eu.kanade.tachiyomi.data.mienna.MiennaPreferences
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.mienna.MiennaLanSource
import okhttp3.Request
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

/**
 * 电脑书库（Mienna PC）篇目与三层子文件夹远程封面模型。
 * 由 [MiennaRemoteCoverFetcher] 复用 [MiennaLanSource.client] 拉取，确保物理 Wi-Fi 直连绕过 Clash TUN，
 * 且 Bearer Token 通过请求头发送、不污染 Coil 磁盘缓存键。
 */
data class MiennaRemoteCover(
    val path: String,
    val version: Long,
) {
    companion object {
        fun forChapter(remoteChapterId: Long, coverVersion: Long): MiennaRemoteCover =
            MiennaRemoteCover(
                path = "/api/v1/covers/chapters/$remoteChapterId",
                version = coverVersion,
            )

        fun forFolder(remoteFolderId: Long, coverVersion: Long): MiennaRemoteCover =
            MiennaRemoteCover(
                path = "/api/v1/covers/folders/$remoteFolderId",
                version = coverVersion,
            )
    }
}

class MiennaRemoteCoverFetcher(
    private val data: MiennaRemoteCover,
    private val options: Options,
    private val preferences: MiennaPreferences,
    private val sourceManager: SourceManager,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val baseUrl = preferences.normalizedBaseUrl()
        val token = preferences.bearerToken.get().trim()
        if (baseUrl.isEmpty() || token.isEmpty()) {
            throw IOException("Mienna PC 未配对")
        }
        val miennaSource = sourceManager.get(MiennaLanSource.ID) as? MiennaLanSource
            ?: throw IOException("Mienna PC 图源未初始化")
        val url = "$baseUrl${data.path}?v=${data.version}"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        val response = miennaSource.client.newCall(req).await()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("加载 Mienna 远程封面失败: HTTP ${response.code}")
        }
        val body = response.body
        val mimeType = body.contentType()?.let { "${it.type}/${it.subtype}" } ?: "image/webp"
        return SourceFetchResult(
            source = ImageSource(
                source = body.source(),
                fileSystem = options.fileSystem,
                metadata = null,
            ),
            mimeType = mimeType,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory(
        private val preferences: MiennaPreferences = Injekt.get(),
        private val sourceManager: SourceManager = Injekt.get(),
    ) : Fetcher.Factory<MiennaRemoteCover> {
        override fun create(
            data: MiennaRemoteCover,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = MiennaRemoteCoverFetcher(data, options, preferences, sourceManager)
    }
}

class MiennaRemoteCoverKeyer : Keyer<MiennaRemoteCover> {
    override fun key(data: MiennaRemoteCover, options: Options): String =
        "mienna-remote-cover:${data.path}:${data.version}"
}
