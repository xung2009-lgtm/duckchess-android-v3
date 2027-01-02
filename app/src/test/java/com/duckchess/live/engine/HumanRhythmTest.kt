package com.duckchess.live.engine

import com.duckchess.live.chess.ChessPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanRhythmTest {
    private val startPos = ChessPosition.fromFen(
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    )!!
    private val middlegame = ChessPosition.fromFen(
        "r1bq1rk1/pppn1ppp/4pn2/3p4/2PP4/2NBPN2/PP3PPP/R1BQ1RK1 w - - 0 8"
    )!!
    private val forcedCheck = ChessPosition.fromFen(
        "7k/8/5K2/8/8/8/8/7R b - - 0 1"
    )!!

    private fun config(clockMs: Int = 180_000, maxMoveMs: Int = 400) =
        HumanRhythm.Config(
            enabled = true,
            clockRemainingMs = clockMs,
            maxUserMovetimeMs = maxMoveMs,
            personalityElo = 2500
        )

    @Test
    fun forcedAndBookMovesAreMuchFasterThanComplexMiddlegame() {
        val forced = HumanRhythm.plan(forcedCheck, config())
        val book = HumanRhythm.plan(startPos, config())
        val complex = HumanRhythm.plan(middlegame, config())
        assertTrue("Forced reply (~${forced.thinkMs}ms) must be quick", forced.thinkMs < 500L)
        assertTrue("Book move (~${book.thinkMs}ms) must be quick", book.thinkMs < 600L)
        assertTrue("Middlegame (~${complex.thinkMs}ms) must be slower", complex.thinkMs > book.thinkMs)
        assertTrue(forced.phase.contains("bắt buộc"))
        assertTrue(book.phase.contains("Khai cuộc"))
    }

    @Test
    fun thinkTimeScalesWithRemainingClockButNeverExceedsItsShare() {
        for (clock in listOf(30_000, 60_000, 180_000, 600_000, 1_800_000)) {
            val plan = HumanRhythm.plan(middlegame, config(clockMs = clock))
            assertTrue("Plan must stay well under clock ($clock ms)", plan.thinkMs <= clock * 0.11)
            assertTrue("Search budget must fit inside think time", plan.searchMs <= plan.thinkMs)
            assertTrue("Extra delay must be non-negative", plan.extraDelayMs >= 0L)
            assertEquals(plan.thinkMs, plan.searchMs + plan.extraDelayMs)
        }
        val bullet = HumanRhythm.plan(middlegame, config(clockMs = 60_000))
        val rapid = HumanRhythm.plan(middlegame, config(clockMs = 600_000))
        assertTrue("Bullet should think faster than rapid", bullet.thinkMs < rapid.thinkMs)
    }

    @Test
    fun planIsDeterministicForSamePositionAndClock() {
        val a = HumanRhythm.plan(middlegame, config())
        val b = HumanRhythm.plan(middlegame, config())
        assertEquals(a, b)
        assertTrue(a.reason.contains("~"))
    }
}
