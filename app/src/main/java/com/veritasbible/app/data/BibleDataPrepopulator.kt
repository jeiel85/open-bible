package com.veritasbible.app.data

import android.content.Context
import android.util.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStreamReader

object BibleDataPrepopulator {
    private const val ASSET_NAME = "bible.json"
    const val EXPECTED_VERSE_COUNT = 31105
    private const val BATCH_SIZE = 1000

    /** 앱 시작(init)과 설정의 다시 가져오기가 동시에 돌아 절이 중복 삽입되는 것을 막는다. */
    private val populateLock = Mutex()

    /**
     * 내장 성경이 전부 들어 있지 않으면 채워야 한다.
     * 0 뿐 아니라, 첫 실행 가져오기가 중간에 끊겨(프로세스 종료 등) 일부만 들어간 상태도 포함한다.
     */
    fun needsPrepopulation(verseCount: Int): Boolean = verseCount < EXPECTED_VERSE_COUNT

    /** (책, 장, 절)을 하나의 키로 묶는다. 이미 들어간 절을 건너뛰는 데 쓴다. */
    fun verseKey(bookId: Int, chapter: Int, verse: Int): Long =
        bookId.toLong() * 1_000_000L + chapter.toLong() * 1_000L + verse.toLong()

    /**
     * 비어 있거나 일부만 들어간 성경 테이블을 채운다. 이미 있는 절은 건너뛰므로
     * 하이라이트(같은 행에 저장됨)와 절 id(메모가 참조함)는 그대로 보존된다.
     */
    suspend fun prepopulateIfEmpty(
        context: Context,
        bibleDao: BibleDao,
        onProgress: suspend (Float, String) -> Unit = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        populateLock.withLock {
            val existingCount = bibleDao.countVerses()
            if (!needsPrepopulation(existingCount)) {
                onProgress(1f, "")
                return@withLock
            }
            val existingKeys: Set<Long> = if (existingCount == 0) {
                emptySet()
            } else {
                bibleDao.getVerseKeys().mapTo(HashSet(existingCount * 2)) {
                    verseKey(it.bookId, it.chapter, it.verse)
                }
            }
            loadFromAssets(context, bibleDao, existingKeys, onProgress)
        }
    }

    /**
     * v5→v6 마이그레이션을 거친 기존 사용자에게 영어 USFM 단락 마커를
     * 한 번에 적용한다. bible.json 의 `pb` 필드만 골라 UPDATE 만 실행.
     * 이미 paragraph mark 가 있는 경우(예: 새로 prepopulate 된 사용자)
     * 빠르게 skip.
     */
    suspend fun syncParagraphMarksIfNeeded(
        context: Context,
        bibleDao: BibleDao,
    ) = withContext(Dispatchers.IO) {
        if (bibleDao.countVerses() == 0) return@withContext
        if (bibleDao.countParagraphStarts() > 0) return@withContext
        context.assets.open(ASSET_NAME).use { input ->
            JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "verses" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                var b = 0
                                var c = 0
                                var v = 0
                                var pb = false
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "b" -> b = reader.nextInt()
                                        "c" -> c = reader.nextInt()
                                        "v" -> v = reader.nextInt()
                                        "pb" -> pb = reader.nextBoolean()
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                                if (pb && b > 0 && c > 0 && v > 0) {
                                    bibleDao.markParagraphStart(b, c, v)
                                }
                            }
                            reader.endArray()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }
        }
    }

    private suspend fun loadFromAssets(
        context: Context,
        bibleDao: BibleDao,
        existingKeys: Set<Long>,
        onProgress: suspend (Float, String) -> Unit,
    ) {
        val bookLookup = HashMap<Int, Pair<String, String>>(66)

        context.assets.open(ASSET_NAME).use { input ->
            JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "books" -> readBooks(reader, bookLookup)
                        "verses" -> readVerses(reader, bookLookup, bibleDao, existingKeys, onProgress)
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }
        }
        onProgress(1f, "")
    }

    private fun readBooks(
        reader: JsonReader,
        bookLookup: MutableMap<Int, Pair<String, String>>,
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            var id = 0
            var ko = ""
            var en = ""
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "id" -> id = reader.nextInt()
                    "ko" -> ko = reader.nextString()
                    "en" -> en = reader.nextString()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (id > 0) {
                bookLookup[id] = ko to en
            }
        }
        reader.endArray()
    }

    private suspend fun readVerses(
        reader: JsonReader,
        bookLookup: Map<Int, Pair<String, String>>,
        bibleDao: BibleDao,
        existingKeys: Set<Long>,
        onProgress: suspend (Float, String) -> Unit,
    ) {
        val batch = ArrayList<BibleVerse>(BATCH_SIZE)
        // 진행률은 이미 들어 있던 절까지 포함해 센다(이어 가져오기에서도 0% 부터 다시 시작하지 않도록).
        var inserted = existingKeys.size
        reader.beginArray()
        while (reader.hasNext()) {
            var b = 0
            var c = 0
            var v = 0
            var ko = ""
            var en = ""
            var pb = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "b" -> b = reader.nextInt()
                    "c" -> c = reader.nextInt()
                    "v" -> v = reader.nextInt()
                    "ko" -> ko = reader.nextString()
                    "en" -> en = reader.nextString()
                    "pb" -> pb = reader.nextBoolean()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            val names = bookLookup[b] ?: continue
            if (verseKey(b, c, v) in existingKeys) continue
            batch.add(
                BibleVerse(
                    book = names.first,
                    bookEn = names.second,
                    bookId = b,
                    chapter = c,
                    verse = v,
                    text = ko.ifEmpty { en },
                    textEn = en.ifEmpty { ko },
                    paragraphStart = pb,
                )
            )

            if (batch.size >= BATCH_SIZE) {
                bibleDao.insertVerses(batch)
                inserted += batch.size
                batch.clear()
                val progress = (inserted.toFloat() / EXPECTED_VERSE_COUNT).coerceIn(0f, 0.99f)
                onProgress(progress, "$inserted / $EXPECTED_VERSE_COUNT")
            }
        }
        reader.endArray()

        if (batch.isNotEmpty()) {
            bibleDao.insertVerses(batch)
            inserted += batch.size
            batch.clear()
        }
        onProgress(1f, "$inserted / $EXPECTED_VERSE_COUNT")
    }
}
