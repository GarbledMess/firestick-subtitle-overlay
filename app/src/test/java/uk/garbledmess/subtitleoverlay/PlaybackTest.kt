package uk.garbledmess.subtitleoverlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Test
import uk.garbledmess.subtitleoverlay.FollowRules.Session

class PlaybackTest {
    private fun s(key: String, playing: Boolean, report: Long = 0, playReport: Long = 0) = Session(key, playing, report, playReport)

    @Test fun pausingDoesNotHandOverToAStuckPlayingSession() {
        // Prime paused at t=1000; another Fire OS session has claimed "playing" since before we started.
        val prime = s("prime", playing = false, report = 1_000, playReport = 500)
        val stuck = s("vizzini", playing = true)
        assertSame(prime, FollowRules.choose(prime, listOf(stuck, prime)))
        // And when Prime resumes, it's still Prime.
        val resumed = s("prime", playing = true, report = 5_000, playReport = 5_000)
        assertSame(resumed, FollowRules.choose(resumed, listOf(stuck, resumed)))
    }

    @Test fun anotherAppThatReallyStartsPlayingTakesOver() {
        val prime = s("prime", playing = false, report = 1_000, playReport = 500)
        val netflix = s("netflix", playing = true, report = 2_000, playReport = 2_000)
        assertSame(netflix, FollowRules.choose(prime, listOf(prime, netflix)))
    }

    @Test fun aPlayingFollowedAppKeepsItsPlace() {
        val prime = s("prime", playing = true, report = 3_000, playReport = 3_000)
        val other = s("other", playing = true, report = 4_000, playReport = 4_000)
        assertSame(prime, FollowRules.choose(prime, listOf(other, prime)))
    }

    @Test fun aStuckSessionPickedAtStartUpGivesWayToARealOne() {
        val stuck = s("vizzini", playing = true)
        val prime = s("prime", playing = false)
        // At start-up nothing has reported yet: the one claiming to play is followed.
        assertSame(stuck, FollowRules.choose(null, listOf(stuck, prime)))
        // Then Prime actually reports playing.
        val primePlaying = s("prime", playing = true, report = 2_000, playReport = 2_000)
        assertSame(primePlaying, FollowRules.choose(stuck, listOf(stuck, primePlaying)))
    }

    @Test fun startUpPrefersTheMostRecentRealReport() {
        val a = s("a", playing = true, report = 100, playReport = 100)
        val b = s("b", playing = true, report = 900, playReport = 900)
        assertSame(b, FollowRules.choose(null, listOf(a, b)))
        assertEquals(null, FollowRules.choose(a, emptyList()))
    }

    @Test fun extrapolatesNormally() {
        assertEquals(178_000L + 37_000, PositionMath.extrapolate(true, 178_000, 10_000, 1f, 10_005, 47_000))
        assertEquals(178_000L, PositionMath.extrapolate(false, 178_000, 10_000, 1f, 10_005, 47_000))
    }

    @Test fun speedZeroWhilePlayingIsTreatedAsNormalSpeed() {
        assertEquals(60_000L, PositionMath.extrapolate(true, 50_000, 1_000, 0f, 1_000, 11_000))
        assertEquals(60_000L, PositionMath.extrapolate(true, 50_000, 1_000, Float.NaN, 1_000, 11_000))
    }

    @Test fun missingOrFutureUpdateTimeCountsFromWhenTheStateArrived() {
        assertEquals(55_000L, PositionMath.extrapolate(true, 50_000, 0, 1f, 6_000, 11_000))
        // Another clock (e.g. wall-clock milliseconds) would put the update far in the future.
        assertEquals(55_000L, PositionMath.extrapolate(true, 50_000, 1_765_000_000_000, 1f, 6_000, 11_000))
    }

    @Test fun stopsAtTheEnd() {
        assertEquals(90_000L, PositionMath.extrapolate(true, 85_000, 1_000, 1f, 1_000, 60_000, durationMs = 90_000))
        assertEquals(120_000L, PositionMath.extrapolate(true, 61_000, 1_000, 1f, 1_000, 60_000, durationMs = -1))
    }

    @Test fun twoTapsFarApartGiveTheFrameRateCorrection() {
        // Subtitles made for 24 fps on a 23.976 video: a line at 50:00 of video is at 49:57.0 in the file.
        val v1 = 2 * 60_000L; val s1 = Math.round(v1 * 0.999000999)
        val v2 = 50 * 60_000L; val s2 = Math.round(v2 * 0.999000999) + 150 // tapped a little late
        assertEquals(0.999000999, SyncMath.scaleFrom(v1, s1, v2, s2)!!, 1e-12)
    }

    @Test fun anUnusualDriftIsKeptAsMeasured() {
        val scale = SyncMath.scaleFrom(0, 0, 40 * 60_000L, 40 * 60_000L - 6_000)!!
        assertEquals(0.9975, scale, 1e-9)
    }

    @Test fun tapsCloseTogetherOrNonsenseGiveNoCorrection() {
        assertEquals(null, SyncMath.scaleFrom(0, 0, 4 * 60_000L, 4 * 60_000L - 3_000))
        assertEquals(null, SyncMath.scaleFrom(0, 0, 20 * 60_000L, 5 * 60_000L))
    }

    @Test fun offsetPutsTheLineAtTheVideoPosition() {
        val scale = 0.999000999
        val offset = SyncMath.offsetFor(3_000_000, 2_997_000, scale)
        // subtitle time = (video − offset) × scale
        assertEquals(2_997_000.0, (3_000_000 - offset) * scale, 1.0)
    }

    // ---------------------------------------------------------------- now playing changes

    private val primeShow = NowPlaying("com.amazon.firebat", "com.amazon.firebat | id:amzn1.dv.gti.lol-s1e1")

    @Test fun switchingToAnAppWithNoTitleDropsTheOldSubtitles() {
        // The reported bug: Prime subtitles kept running on Netflix, which publishes no metadata.
        assertFalse(NowPlayingRules.keepLoaded(primeShow, NowPlaying("com.netflix.ninja", null)))
    }

    @Test fun switchingToAnotherAppWithATitleDropsTheOldSubtitles() {
        assertFalse(NowPlayingRules.keepLoaded(primeShow, NowPlaying("com.netflix.ninja", "com.netflix.ninja | some show")))
    }

    @Test fun anotherTitleInTheSameAppDropsTheOldSubtitles() {
        assertFalse(NowPlayingRules.keepLoaded(primeShow, NowPlaying("com.amazon.firebat", "com.amazon.firebat | id:amzn1.dv.gti.lol-s1e2")))
    }

    @Test fun theSameAppLosingItsTitleDropsTheOldSubtitles() {
        assertFalse(NowPlayingRules.keepLoaded(primeShow, NowPlaying("com.amazon.firebat", null)))
    }

    @Test fun theSameTitleKeepsItsSubtitles() {
        assertTrue(NowPlayingRules.keepLoaded(primeShow, primeShow.copy()))
    }

    @Test fun aHandPickForAnUnknownTitleSurvivesUntilAnotherAppPlays() {
        val netflixUnknown = NowPlaying("com.netflix.ninja", null)
        // Picked by hand while Netflix said nothing; Netflix then names the show: keep it.
        assertTrue(NowPlayingRules.keepLoaded(netflixUnknown, NowPlaying("com.netflix.ninja", "com.netflix.ninja | some show")))
        // But Netflix with no title to Disney+ with no title is still another app.
        assertFalse(NowPlayingRules.keepLoaded(netflixUnknown, NowPlaying("com.disney.disneyplus", null)))
    }

    @Test fun subtitlesPickedBeforeAnythingPlaysGoWithWhateverStarts() {
        assertTrue(NowPlayingRules.keepLoaded(null, NowPlaying("com.netflix.ninja", null)))
        assertTrue(NowPlayingRules.keepLoaded(NowPlaying(null, null), primeShow))
    }
}
