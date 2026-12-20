package eu.kanade.tachiyomi.data.backup

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import eu.kanade.tachiyomi.data.backup.create.creators.PersonalListsBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupPersonalList
import eu.kanade.tachiyomi.data.backup.models.BackupPersonalListItem
import eu.kanade.tachiyomi.data.backup.restore.restorers.PersonalListsRestorer
import eu.kanade.tachiyomi.data.manga.PersonalList
import eu.kanade.tachiyomi.data.manga.PersonalListItem
import eu.kanade.tachiyomi.data.manga.PersonalListItemDraft
import eu.kanade.tachiyomi.data.manga.PersonalListSnapshot
import eu.kanade.tachiyomi.data.manga.PersonalListStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.data.Chapters
import tachiyomi.data.ChaptersQueries
import tachiyomi.data.Database
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.Manga

class PersonalListsBackupTest {

    @Test
    fun `creator exports custom lists with whole-work items, chapter items and notes`() = runTest {
        val list = PersonalList(
            id = 5L,
            slug = "preset_authors",
            name = "关注作者",
            colorKey = "teal",
            iconKey = "person",
            sortOrder = 2,
            createdAt = 1000L,
        )
        val mangaItem = PersonalListItem(
            id = 1L,
            listId = 5L,
            mangaId = 10L,
            mangaTitle = "Author A",
            mangaSource = 0L,
            mangaUrl = "Author A",
            mangaThumbnailUrl = null,
            mangaFavorite = true,
            mangaCoverLastModified = 0L,
            mangaChapterFlags = 0L,
            chapterId = null,
            chapterName = null,
            chapterTranslatedName = null,
            chapterUrl = null,
            chapterVersion = null,
            chapterDateUpload = null,
            note = "画风稳定",
            addedAt = 2000L,
        )
        val chapterItem = mangaItem.copy(
            id = 2L,
            chapterId = 20L,
            chapterName = "单篇1",
            chapterUrl = "Author A/ep1.cbz",
            note = "第3话弃坑",
            addedAt = 3000L,
        )
        val store = mockk<PersonalListStore> {
            coEvery { snapshot() } returns PersonalListSnapshot(listOf(list), listOf(mangaItem, chapterItem))
        }

        val exported = PersonalListsBackupCreator(store)()
        assertEquals(1, exported.size)
        val first = exported.single()
        assertEquals("关注作者", first.name)
        assertEquals("teal", first.colorKey)
        assertEquals(2, first.items.size)
        assertNull(first.items[0].chapterUrl)
        assertEquals("画风稳定", first.items[0].note)
        assertEquals("Author A/ep1.cbz", first.items[1].chapterUrl)
        assertEquals("第3话弃坑", first.items[1].note)
    }

    @Test
    fun `restorer reuses existing list by slug, creates missing list, and restores both granularities`() = runTest {
        val existingList = PersonalList(1L, "preset_dropped", "已放弃", "coral", "block", 1, 500L)
        val createdList = PersonalList(2L, null, "待补", "blue", "star", 2, 900L)

        val store = mockk<PersonalListStore>(relaxed = true)
        coEvery { store.snapshot() } returns PersonalListSnapshot(listOf(existingList), emptyList())
        coEvery { store.createList(any(), any(), any(), any(), any()) } returns createdList

        val mangaA = Manga.create().copy(id = 100L, source = 0L, url = "WorkA")
        val getManga = mockk<GetMangaByUrlAndSourceId>()
        coEvery { getManga.await("WorkA", 0L) } returns mangaA
        coEvery { getManga.await("Missing", 0L) } returns null

        val chapterRow = mockk<Chapters> { every { _id } returns 555L }
        val chapterQuery = object : Query<Chapters>({ chapterRow }) {
            override fun addListener(listener: Listener) = Unit
            override fun removeListener(listener: Listener) = Unit
            override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> {
                var emitted = false
                val cursor = object : SqlCursor {
                    override fun next(): QueryResult<Boolean> = QueryResult.Value(!emitted.also { emitted = true })
                    override fun getString(index: Int): String? = null
                    override fun getLong(index: Int): Long? = null
                    override fun getBytes(index: Int): ByteArray? = null
                    override fun getDouble(index: Int): Double? = null
                    override fun getBoolean(index: Int): Boolean? = null
                }
                return mapper(cursor)
            }
        }
        val chaptersQueries = mockk<ChaptersQueries>()
        every { chaptersQueries.getChapterByUrlAndMangaId("WorkA/ch1.cbz", 100L) } returns chapterQuery
        val database = mockk<Database> { every { this@mockk.chaptersQueries } returns chaptersQueries }

        val backupLists = listOf(
            BackupPersonalList(
                name = "已放弃",
                slug = "preset_dropped",
                colorKey = "coral",
                iconKey = "block",
                sortOrder = 0,
                items = listOf(
                    BackupPersonalListItem(0L, "WorkA", null, "太虐了", 111L),
                    BackupPersonalListItem(0L, "Missing", null, "不存在", 112L),
                ),
            ),
            BackupPersonalList(
                name = "待补",
                slug = null,
                colorKey = "blue",
                iconKey = "star",
                sortOrder = 1,
                items = listOf(
                    BackupPersonalListItem(0L, "WorkA", "WorkA/ch1.cbz", "留着看", 222L),
                ),
            ),
        )

        val draftsSlot = slot<Collection<PersonalListItemDraft>>()
        coEvery { store.addDrafts(capture(draftsSlot)) } returns Unit

        PersonalListsRestorer(database, store, getManga)(backupLists)

        coVerify(exactly = 1) { store.createList("待补", "blue", "star", null, any()) }
        val drafts = draftsSlot.captured.toList()
        assertEquals(2, drafts.size)
        assertEquals(PersonalListItemDraft(1L, 100L, null, "太虐了", 111L), drafts[0])
        assertEquals(PersonalListItemDraft(2L, 100L, 555L, "留着看", 222L), drafts[1])
    }

    @Test
    fun `backup protobuf round-trips backupPersonalLists field 109`() {
        val original = Backup(
            backupManga = emptyList(),
            backupPersonalLists = listOf(
                BackupPersonalList(
                    name = "关注作者",
                    slug = "preset_authors",
                    colorKey = "teal",
                    iconKey = "person",
                    sortOrder = 2,
                    createdAt = 1234L,
                    items = listOf(
                        BackupPersonalListItem(0L, "AuthorA", null, "宝藏画师", 5678L),
                        BackupPersonalListItem(0L, "AuthorA", "AuthorA/ep1.cbz", "", 5679L),
                    ),
                ),
            ),
        )
        val proto = ProtoBuf
        val decoded = proto.decodeFromByteArray<Backup>(proto.encodeToByteArray(original))
        assertEquals(original.backupPersonalLists, decoded.backupPersonalLists)
    }
}
