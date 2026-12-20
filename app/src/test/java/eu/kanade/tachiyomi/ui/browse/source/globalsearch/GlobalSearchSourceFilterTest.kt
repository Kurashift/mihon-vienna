package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import eu.kanade.tachiyomi.source.Source
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource

class GlobalSearchSourceFilterTest {

    @Test
    fun `local source is included even when other language is not enabled`() {
        val local = source(LocalSource.ID, "Local source", "other")
        val enabled = source(1L, "Alpha", "zh")
        val disabledLang = source(2L, "Beta", "ja")
        val otherOnline = source(3L, "Other Online", "other")

        val result = filterEnabledGlobalSearchSources(
            sources = listOf(disabledLang, local, otherOnline, enabled),
            enabledLanguages = setOf("all", "en", "zh"),
            disabledSources = emptySet(),
            pinnedSources = emptySet(),
        )

        assertEquals(listOf(enabled, local), result)
    }

    @Test
    fun `disabled local source is excluded`() {
        val local = source(LocalSource.ID, "Local source", "other")
        val enabled = source(1L, "Alpha", "zh")

        val result = filterEnabledGlobalSearchSources(
            sources = listOf(local, enabled),
            enabledLanguages = setOf("all", "en", "zh"),
            disabledSources = setOf(LocalSource.ID.toString()),
            pinnedSources = emptySet(),
        )

        assertEquals(listOf(enabled), result)
    }

    @Test
    fun `pinned local source sorts ahead of unpinned sources`() {
        val local = source(LocalSource.ID, "Local source", "other")
        val enabled = source(1L, "Alpha", "zh")

        val result = filterEnabledGlobalSearchSources(
            sources = listOf(enabled, local),
            enabledLanguages = setOf("all", "en", "zh"),
            disabledSources = emptySet(),
            pinnedSources = setOf(LocalSource.ID.toString()),
        )

        assertEquals(listOf(local, enabled), result)
    }

    @Test
    fun `mergeTransientSearchMemo carries matched chapter from remote search result`() {
        val localFavorite = Manga.create().copy(
            id = 42L,
            source = LocalSource.ID,
            url = "collection-a",
            title = "Collection A",
            favorite = true,
            memo = JsonObject(emptyMap()),
        )
        val remoteHit = localFavorite.copy(
            memo = JsonObject(mapOf(LocalSource.MATCHED_CHAPTER_KEY to JsonPrimitive("Inner Manga Title"))),
        )

        val merged = mergeTransientSearchMemo(localFavorite, remoteHit)

        assertEquals(42L, merged.id)
        assertEquals(true, merged.favorite)
        assertEquals(JsonPrimitive("Inner Manga Title"), merged.memo[LocalSource.MATCHED_CHAPTER_KEY])
    }

    @Test
    fun `mergeTransientSearchMemo clears stale matched chapter when title matches directly`() {
        val localCached = Manga.create().copy(
            id = 42L,
            source = LocalSource.ID,
            url = "collection-a",
            title = "Collection A",
            memo = JsonObject(mapOf(LocalSource.MATCHED_CHAPTER_KEY to JsonPrimitive("Old Chapter"))),
        )
        val remoteTitleHit = localCached.copy(memo = JsonObject(emptyMap()))

        val merged = mergeTransientSearchMemo(localCached, remoteTitleHit)

        assertNull(merged.memo[LocalSource.MATCHED_CHAPTER_KEY])
    }

    private fun source(sourceId: Long, sourceName: String, sourceLang: String): Source = mockk {
        every { id } returns sourceId
        every { name } returns sourceName
        every { lang } returns sourceLang
    }
}
