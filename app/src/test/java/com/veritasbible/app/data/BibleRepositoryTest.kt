package com.veritasbible.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.veritasbible.app.repository.BibleRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BibleRepositoryTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: BibleRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BibleRepository(context, db.bibleDao(), db.noteDao(), db.userDao(), db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun verse(bookId: Int, chapter: Int, verse: Int, text: String, highlight: String? = null) =
        BibleVerse(
            book = "책$bookId",
            bookEn = "Book$bookId",
            bookId = bookId,
            chapter = chapter,
            verse = verse,
            text = text,
            textEn = text,
            highlightColor = highlight
        )

    @Test
    fun search_treatsPercentAndUnderscoreLiterally() = runTest {
        val bs = 92.toChar().toString() // 백슬래시
        db.bibleDao().insertVerses(
            listOf(
                verse(1, 1, 1, "100% 순종"),
                verse(1, 1, 2, "a_b"),
                verse(1, 1, 3, "abc 평범한 구절"),
                verse(1, 1, 4, "c${bs}d"),
            )
        )

        assertEquals(listOf("a_b"), repository.searchVerses("_").first().map { it.text })
        assertEquals(listOf("100% 순종"), repository.searchVerses("%").first().map { it.text })
        assertEquals(listOf("c${bs}d"), repository.searchVerses(bs).first().map { it.text })
        assertEquals(listOf("abc 평범한 구절"), repository.searchVerses("평범").first().map { it.text })
    }

    @Test
    fun importBackup_malformedEntryRollsBackAndKeepsExistingData() = runTest {
        db.bibleDao().insertVerses(listOf(verse(1, 1, 1, "태초에", highlight = "#FFF59D")))
        repository.saveNoteWithEncryption(1, "책1", 1, 1, "기존 메모")
        repository.addReadingLog(10, 1, 60)

        // notes 는 정상이지만 logs 항목에 필수 키(duration)가 빠진 손상 백업.
        val backup = JSONObject()
            .put("notes", JSONArray().put(
                JSONObject()
                    .put("verseId", 1).put("book", "책1").put("chapter", 1).put("verse", 1)
                    .put("content", "백업 메모").put("createdAt", 1L)
            ))
            .put("highlights", JSONArray())
            .put("logs", JSONArray().put(
                JSONObject().put("dateString", "2026-01-01").put("countVerses", 1).put("countChapters", 0)
            ))
        val payload = CryptoUtils.encrypt(backup.toString(), "pw")

        val ok = repository.importEncryptedBackup(payload, "pw")

        assertFalse(ok)
        val notes = db.noteDao().getAllNotes()
        assertEquals(1, notes.size)
        assertEquals("기존 메모", CryptoUtils.decrypt(notes.single().content))
        assertEquals("#FFF59D", db.bibleDao().getHighlightedVerses().single().highlightColor)
        assertEquals(1, db.userDao().getAllLogs().size)
    }

    @Test
    fun prepopulate_resumesPartialImportWithoutDuplicatesAndKeepsHighlights() = runTest {
        // 첫 실행 가져오기가 창세기 1:1~1:3 까지만 들어가고 끊긴 상태를 흉내 낸다.
        val partial = (1..3).map { v ->
            BibleVerse(
                book = "창세기", bookEn = "Genesis", bookId = 1, chapter = 1, verse = v,
                text = "부분 $v", textEn = "partial $v",
                highlightColor = if (v == 1) "#FFF59D" else null
            )
        }
        db.bibleDao().insertVerses(partial)
        val highlightedId = db.bibleDao().getHighlightedVerses().single().id

        BibleDataPrepopulator.prepopulateIfEmpty(context, db.bibleDao())

        assertEquals(BibleDataPrepopulator.EXPECTED_VERSE_COUNT, db.bibleDao().countVerses())
        val keys = db.bibleDao().getVerseKeys()
            .map { BibleDataPrepopulator.verseKey(it.bookId, it.chapter, it.verse) }
        assertEquals(keys.size, keys.toSet().size)
        val highlighted = db.bibleDao().getHighlightedVerses().single()
        assertEquals(highlightedId, highlighted.id)
        assertEquals(1, highlighted.verse)

        // 다시 불러도 아무것도 더 들어가지 않는다.
        BibleDataPrepopulator.prepopulateIfEmpty(context, db.bibleDao())
        assertEquals(BibleDataPrepopulator.EXPECTED_VERSE_COUNT, db.bibleDao().countVerses())
    }
}
