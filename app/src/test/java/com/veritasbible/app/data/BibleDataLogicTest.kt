package com.veritasbible.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 순수 로직(JVM) 검증: 가져오기 필요 판정, 절 키, LIKE 이스케이프. */
class BibleDataLogicTest {

    @Test
    fun needsPrepopulation_trueForEmptyAndPartialTables() {
        assertTrue(BibleDataPrepopulator.needsPrepopulation(0))
        assertTrue(BibleDataPrepopulator.needsPrepopulation(1000))
        assertTrue(BibleDataPrepopulator.needsPrepopulation(BibleDataPrepopulator.EXPECTED_VERSE_COUNT - 1))
    }

    @Test
    fun needsPrepopulation_falseWhenComplete() {
        assertFalse(BibleDataPrepopulator.needsPrepopulation(BibleDataPrepopulator.EXPECTED_VERSE_COUNT))
    }

    @Test
    fun verseKey_isUniqueAcrossBookChapterVerseBoundaries() {
        // 시편 150장, 시편 119:176 같은 가장 큰 장·절 번호에서도 겹치지 않아야 한다.
        val keys = listOf(
            BibleDataPrepopulator.verseKey(19, 119, 176),
            BibleDataPrepopulator.verseKey(19, 150, 6),
            BibleDataPrepopulator.verseKey(19, 1, 1),
            BibleDataPrepopulator.verseKey(20, 1, 1),
            BibleDataPrepopulator.verseKey(1, 11, 1),
            BibleDataPrepopulator.verseKey(1, 1, 11),
            BibleDataPrepopulator.verseKey(66, 22, 21),
        )
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun escapeLikePattern_escapesWildcardsAndEscapeChar() {
        val bs = 92.toChar().toString() // 백슬래시
        assertEquals("50${bs}%", escapeLikePattern("50%"))
        assertEquals("a${bs}_b", escapeLikePattern("a_b"))
        assertEquals("c${bs}${bs}d", escapeLikePattern("c${bs}d"))
        assertEquals("하나님의 사랑", escapeLikePattern("하나님의 사랑"))
        assertEquals("it's", escapeLikePattern("it's"))
    }
}
