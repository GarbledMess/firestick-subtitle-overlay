package uk.garbledmess.subtitleoverlay

import org.junit.Assert.assertEquals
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
}
