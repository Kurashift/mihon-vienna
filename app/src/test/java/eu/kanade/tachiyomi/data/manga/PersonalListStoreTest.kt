package eu.kanade.tachiyomi.data.manga

import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter

class PersonalListStoreTest {

    @Test
    fun `createList uses RETURNING id inside transaction and updates live lists`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeScope = CoroutineScope(SupervisorJob() + dispatcher)
        val driver = InMemoryPersonalListsDriver()
        val tombstones = FakePreference("")
        val store = createStore(driver, storeScope, dispatcher, tombstones)

        try {
            store.recordExternalListDeletion(slug = null, name = "待补", deletedAt = 1234L)
            assertTrue(store.exportTombstones().deletedLists.isNotEmpty())

            val first = store.createList(
                name = "  待补  ",
                colorKey = "blue",
                iconKey = "star",
                createdAt = 5000L,
            )
            val second = store.createList(
                name = "精选",
                colorKey = "rose",
                iconKey = "bookmark",
                createdAt = 6000L,
            )

            assertTrue(first.id > 0L)
            assertEquals("待补", first.name)
            assertEquals("blue", first.colorKey)
            assertEquals("star", first.iconKey)
            assertEquals(3, first.sortOrder)
            assertEquals(first.id + 1L, second.id)
            assertEquals(4, second.sortOrder)

            assertEquals(5, store.lists.value.size)
            assertTrue(store.lists.value.any { it.id == first.id && it.name == "待补" })
            assertTrue(store.lists.value.any { it.id == second.id && it.name == "精选" })
            assertTrue(store.exportTombstones().deletedLists.isEmpty())

            assertFalse(
                driver.executedSql.any { it.contains("last_insert_rowid", ignoreCase = true) },
                "Must not depend on connection-local last_insert_rowid()",
            )
            assertTrue(driver.returningInsertInsideTransactionCount >= 2)
        } finally {
            storeScope.cancel()
        }
    }

    @Test
    fun `getOrCreateDefaultMarksList recreates deleted default list using RETURNING id`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeScope = CoroutineScope(SupervisorJob() + dispatcher)
        val driver = InMemoryPersonalListsDriver()
        val store = createStore(driver, storeScope, dispatcher)

        try {
            store.ensureInitialized()
            val original = store.lists.value.first { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG }
            store.deleteList(original.id, recordTombstone = false)
            assertTrue(store.lists.value.none { it.slug == PersonalListStore.DEFAULT_MARKS_LIST_SLUG })

            val recreatedId = store.getOrCreateDefaultMarksList("标记")
            assertTrue(recreatedId > original.id)
            val recreated = store.lists.value.firstOrNull { it.id == recreatedId }
            assertEquals(PersonalListStore.DEFAULT_MARKS_LIST_SLUG, recreated?.slug)
            assertEquals("标记", recreated?.name)
            assertEquals(1, driver.returningInsertInsideTransactionCount)
        } finally {
            storeScope.cancel()
        }
    }

    private fun createStore(
        driver: SqlDriver,
        storeScope: CoroutineScope,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        tombstonePref: Preference<String>? = null,
    ): PersonalListStore {
        val database = Database(
            driver = driver,
            historyAdapter = History.Adapter(DateColumnAdapter),
            mangasAdapter = Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            chaptersAdapter = Chapters.Adapter(MemoColumnAdapter),
        )
        return PersonalListStore(
            database = database,
            initializedPreference = FakePreference(false),
            legacyMarksPreference = FakePreference(""),
            defaultMarksName = "标记清单",
            defaultDroppedName = "已放弃",
            defaultAuthorsName = "关注作者",
            scope = storeScope,
            deletionTombstonePreference = tombstonePref,
            ioDispatcher = dispatcher,
        )
    }

    private class FakePreference<T>(
        private val default: T,
    ) : Preference<T> {
        private var current: T = default
        private var setFlag: Boolean = false
        private val flow = MutableStateFlow(default)

        override fun key(): String = "fake"
        override fun get(): T = current
        override fun set(value: T) {
            current = value
            setFlag = true
            flow.value = value
        }
        override fun isSet(): Boolean = setFlag
        override fun delete() {
            current = default
            setFlag = false
            flow.value = default
        }
        override fun defaultValue(): T = default
        override fun changes(): Flow<T> = flow
        override fun stateIn(scope: CoroutineScope) = flow
    }

    private class InMemoryPersonalListsDriver : SqlDriver {
        private data class Row(
            val id: Long,
            val slug: String?,
            val name: String,
            val colorKey: String,
            val iconKey: String,
            val sortOrder: Long,
            val createdAt: Long,
        )

        private val rows = mutableListOf<Row>()
        private var nextId = 10L
        private var transaction: Transacter.Transaction? = null
        val executedSql = mutableListOf<String>()
        var returningInsertInsideTransactionCount = 0

        override fun newTransaction(): QueryResult<Transacter.Transaction> {
            val enclosing = transaction
            val created = object : Transacter.Transaction() {
                override val enclosingTransaction: Transacter.Transaction? = enclosing
                override fun endTransaction(successful: Boolean): QueryResult<Unit> {
                    transaction = enclosing
                    return QueryResult.Value(Unit)
                }
            }
            transaction = created
            return QueryResult.Value(created)
        }

        override fun currentTransaction(): Transacter.Transaction? = transaction

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            val normalized = sql.trim()
            executedSql += normalized
            val args = captureArgs(binders)
            when {
                normalized.startsWith("INSERT INTO personal_lists") -> {
                    insertRow(args)
                    return QueryResult.Value(1L)
                }
                normalized.startsWith("DELETE FROM personal_lists") -> {
                    val targetId = args[0] as Long
                    val removed = rows.removeAll { it.id == targetId }
                    return QueryResult.Value(if (removed) 1L else 0L)
                }
                else -> return QueryResult.Value(0L)
            }
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            val normalized = sql.trim()
            executedSql += normalized
            val args = captureArgs(binders)
            val resultRows: List<List<Any?>> = when {
                normalized.contains("last_insert_rowid", ignoreCase = true) -> {
                    // 模拟 AndroidxSqliteDriver WAL 读写分离连接池下独立读连接返回 0
                    listOf(listOf(0L))
                }
                normalized.startsWith("INSERT INTO personal_lists") && normalized.contains("RETURNING _id") -> {
                    check(transaction != null) { "Expected INSERT ... RETURNING inside a write transaction" }
                    returningInsertInsideTransactionCount++
                    val id = insertRow(args)
                    listOf(listOf(id))
                }
                normalized.startsWith("SELECT _id, slug, name") && normalized.contains("WHERE slug = ?") -> {
                    val slug = args[0] as String?
                    rows.filter { it.slug == slug }.map { it.toColumns() }
                }
                normalized.startsWith("SELECT _id, slug, name") -> {
                    rows.sortedWith(compareBy<Row>({ it.sortOrder }, { it.id })).map { it.toColumns() }
                }
                normalized.contains("|| '|' ||") -> {
                    listOf(listOf("${rows.size}:0|0:0"))
                }
                normalized.contains("FROM personal_list_items") -> {
                    emptyList()
                }
                else -> emptyList()
            }
            return mapper(ListCursor(resultRows))
        }

        private fun insertRow(args: Map<Int, Any?>): Long {
            val id = nextId++
            rows += Row(
                id = id,
                slug = args[0] as String?,
                name = args[1] as String,
                colorKey = args[2] as String,
                iconKey = args[3] as String,
                sortOrder = args[4] as Long,
                createdAt = args[5] as Long,
            )
            return id
        }

        private fun Row.toColumns(): List<Any?> = listOf(id, slug, name, colorKey, iconKey, sortOrder, createdAt)

        private fun captureArgs(binders: (SqlPreparedStatement.() -> Unit)?): Map<Int, Any?> {
            val map = LinkedHashMap<Int, Any?>()
            val stmt = object : SqlPreparedStatement {
                override fun bindBytes(index: Int, bytes: ByteArray?) {
                    map[index] = bytes
                }
                override fun bindLong(index: Int, long: Long?) {
                    map[index] = long
                }
                override fun bindDouble(index: Int, double: Double?) {
                    map[index] = double
                }
                override fun bindString(index: Int, string: String?) {
                    map[index] = string
                }
                override fun bindBoolean(index: Int, boolean: Boolean?) {
                    map[index] = boolean
                }
            }
            binders?.invoke(stmt)
            return map
        }

        override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun notifyListeners(vararg queryKeys: String) = Unit
        override fun close() = Unit
    }

    private class ListCursor(
        private val rows: List<List<Any?>>,
    ) : SqlCursor {
        private var index = -1
        override fun next(): QueryResult<Boolean> = QueryResult.Value(++index < rows.size)
        override fun getString(index: Int): String? = rows[this.index][index] as String?
        override fun getLong(index: Int): Long? = rows[this.index][index] as Long?
        override fun getBytes(index: Int): ByteArray? = rows[this.index][index] as ByteArray?
        override fun getDouble(index: Int): Double? = rows[this.index][index] as Double?
        override fun getBoolean(index: Int): Boolean? = rows[this.index][index] as Boolean?
    }
}
