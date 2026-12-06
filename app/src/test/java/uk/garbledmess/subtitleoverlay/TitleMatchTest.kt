package uk.garbledmess.subtitleoverlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleMatchTest {
    @Test fun rejectsOtherTitlesSharingAWord() {
        assertFalse(TitleMatch.matches("Wellington Paranormal", "Paranormal Activity"))
        assertFalse(TitleMatch.matches("Wellington Paranormal", "Paranormal Activity 2"))
        assertTrue(TitleMatch.matches("Wellington Paranormal", "Wellington Paranormal · Cop Ghost"))
        assertTrue(TitleMatch.matches("wellington paranormal", "Wellington Paranormal"))
    }

    @Test fun ignoresPunctuationArticlesAndAccents() {
        assertTrue(TitleMatch.matches("The Office", "Office (US)"))
        assertTrue(TitleMatch.matches("Amelie", "Amélie"))
        assertTrue(TitleMatch.matches("Law and Order", "Law & Order: SVU"))
    }

    @Test fun ranksExactAboveLonger() {
        assertEquals(0, TitleMatch.rank("Wellington Paranormal", "Wellington Paranormal"))
        assertEquals(1, TitleMatch.rank("Wellington Paranormal", "Wellington Paranormal Special"))
        assertEquals(2, TitleMatch.rank("Wellington Paranormal", "Paranormal Activity"))
    }

    @Test fun appNamesAreGeneric() {
        assertTrue(TitleMatch.isGeneric("Prime Video"))
        assertTrue(TitleMatch.isGeneric("Amazon Prime Video"))
        assertTrue(TitleMatch.isGeneric("Netflix"))
        assertTrue(TitleMatch.isGeneric("primevideo"))
        assertTrue(TitleMatch.isGeneric("PRIME_VIDEO"))
        assertTrue(TitleMatch.isGeneric("Some App", appLabel = "Some App"))
        assertTrue(TitleMatch.isGeneric(""))
        assertTrue(TitleMatch.isGeneric(null))
        assertFalse(TitleMatch.isGeneric("Wellington Paranormal"))
    }
}
