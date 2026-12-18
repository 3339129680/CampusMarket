package edu.campus.market

import org.junit.Assert.*
import org.junit.Test

class ListingTextTest {
    @Test fun singleLineIsValidWithoutDuplicatingTheTextOnEdit() {
        val copy = ListingText.fromInput("  高等数学上册  ")
        assertEquals("高等数学上册", copy.title)
        assertTrue(copy.description.isNotBlank())
        assertEquals(copy.title, copy.combined())
        assertTrue(ListingText.fromInput(" \n ").title.isEmpty())
    }

    @Test fun legacyTitleAndBodySurviveEditing() {
        val copy = ListingText("高等数学", "九成新\n可面交")
        assertEquals("高等数学\n九成新\n可面交", copy.combined())
        assertEquals(copy, ListingText.fromInput(copy.combined()))
        val max = ListingText("书".repeat(60), "页".repeat(800))
        assertEquals(max, ListingText.fromInput(max.combined()))
    }

    @Test fun longFirstLineKeepsFullCopyAndDoesNotSplitEmoji() {
        val original = "书".repeat(58) + "📘九成新\n图书馆面交"
        val copy = ListingText.fromInput(original)
        assertEquals("书".repeat(58) + "…", copy.title)
        assertTrue(copy.summaryOnly)
        assertEquals(original, copy.combined())
    }
}
