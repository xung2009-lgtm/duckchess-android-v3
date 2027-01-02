package com.duckchess.live.engine

import com.duckchess.live.chess.ChessPosition
import com.duckchess.live.model.EngineInfoRepository
import com.duckchess.live.model.EngineKind
import com.duckchess.live.model.EngineLine
import com.duckchess.live.model.EvalScore
import com.duckchess.live.model.EvalType
import com.duckchess.live.model.MoveCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanLikeEngineRankerTest {
    private val startPos = ChessPosition.fromFen(
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    )!!

    private fun line(rank: Int, move: String, san: String, cp: Int, depth: Int = 18): EngineLine =
        EngineLine(
            rank = rank,
            move = move,
            san = san,
            evaluation = EvalScore(EvalType.CP, cp),
            depth = depth,
            pv = listOf(move)
        )

    @Test
    fun clampsAndLabelsHumanEloBands() {
        assertEquals(1100, HumanLikeEngineRanker.clampHumanElo(900))
        assertEquals(1400, HumanLikeEngineRanker.clampHumanElo(1449))
        assertEquals(1900, HumanLikeEngineRanker.clampHumanElo(2200))
        assertEquals("Maia-1500", EngineKind.MAIA.modelLabel(1500))
        assertEquals("Allie-1900", EngineKind.ALLIE.modelLabel(2500))
        assertEquals("Stockfish", EngineKind.STOCKFISH.modelLabel(1500))
        assertEquals(EngineKind.MAIA, EngineKind.fromId("maia"))
        assertEquals(EngineKind.STOCKFISH, EngineKind.fromId(null))
    }

    @Test
    fun softmaxNormalizesAndTemperatureFlattensDistribution() {
        val logits = listOf(2.0, 1.0, 0.0)
        val sharp = HumanLikeEngineRanker.softmax(logits, 0.3)
        val flat = HumanLikeEngineRanker.softmax(logits, 2.0)
        assertEquals(1.0, sharp.sum(), 1e-9)
        assertEquals(1.0, flat.sum(), 1e-9)
        assertTrue(sharp[0] > flat[0])
        assertTrue(flat[2] > sharp[2])
    }

    @Test
    fun maiaPrefersNaturalHumanDevelopmentOverDeepEngineOnlyMoveAtLowElo() {
        val lines = listOf(
            line(1, "h2h4", "h4", cp = 120),
            line(2, "g1f3", "Nf3", cp = -80),
            line(3, "e2e4", "e4", cp = -95)
        )
        val lowElo = HumanLikeEngineRanker.rank(
            startPos, lines, EngineKind.MAIA, humanElo = 1100, limit = 3
        )!!
        val highElo = HumanLikeEngineRanker.rank(
            startPos, lines, EngineKind.MAIA, humanElo = 1900, limit = 3
        )!!
        assertEquals("Maia-1100", lowElo.label)
        assertEquals("Maia-1900", highElo.label)
        assertTrue("Maia-1100 should favour Nf3 over h4", lowElo.bestMove == "g1f3")
        assertTrue("Maia-1900 should follow the stronger engine move h4", highElo.bestMove == "h2h4")
        assertEquals(EvalScore(EvalType.CP, 120), lowElo.evaluation)
        assertEquals(1, lowElo.depth)
        assertEquals(MoveCategory.BEST, lowElo.suggestions.first().category)
        assertEquals(3, lowElo.suggestions.size)
    }

    @Test
    fun allieAppliesBlunderGuardAndUsesShallowSearchDepth() {
        val lines = listOf(
            line(1, "e2e4", "e4", cp = 60),
            line(2, "g1f3", "Nf3", cp = 40),
            line(3, "f2f3", "f3", cp = -950)
        )
        val result = HumanLikeEngineRanker.rank(
            startPos, lines, EngineKind.ALLIE, humanElo = 1500, limit = 3
        )!!
        assertEquals("Allie-1500", result.label)
        assertEquals(2, result.depth)
        assertTrue("Allie must prune catastrophic blunders", result.suggestions.none { it.move == "f2f3" })
        assertTrue(result.suggestions.first().reason!!.contains("đã lọc sai lầm"))
    }

    @Test
    fun rankingIsDeterministicAndIgnoresIllegalMoves() {
        val lines = listOf(
            line(1, "zzzz", "???", cp = 500),
            line(2, "e2e4", "e4", cp = 25),
            line(3, "d2d4", "d4", cp = 20),
            line(4, "g1f3", "Nf3", cp = 10)
        )
        val first = HumanLikeEngineRanker.rank(startPos, lines, EngineKind.MAIA, 1500, limit = 2)!!
        val second = HumanLikeEngineRanker.rank(startPos, lines, EngineKind.MAIA, 1500, limit = 2)!!
        assertEquals(first.suggestions.map { it.move }, second.suggestions.map { it.move })
        assertEquals(2, first.suggestions.size)
        assertTrue(first.suggestions.none { it.move == "zzzz" })
        assertTrue("Loss must be non-negative", first.suggestions.all { it.lossCp >= 0 })
    }

    @Test
    fun humanGmVetoesComputerLookingMovesAndPicksStrongestNaturalMove() {
        // Stockfish #1 is a weird flank pawn push h4 (+70cp), #2/#3 are natural GM moves.
        val lines = listOf(
            line(1, "h2h4", "h4", cp = 70),
            line(2, "g1f3", "Nf3", cp = 55),
            line(3, "e2e4", "e4", cp = 40),
            line(4, "d2d4", "d4", cp = 35)
        )
        val gm = HumanLikeEngineRanker.rank(startPos, lines, EngineKind.HUMAN_GM, 1500, limit = 3)!!
        assertEquals("GM Human", gm.label)
        assertEquals("g1f3", gm.bestMove)
        assertTrue("GM Human must veto unnatural h4", gm.suggestions.none { it.move == "h2h4" })
        assertEquals(2, gm.depth)
        assertEquals(EvalScore(EvalType.CP, 70), gm.evaluation)
        assertTrue(gm.suggestions.first().reason!!.contains("nước người tự nhiên"))
    }

    @Test
    fun humanGmUsesWinningMoveWhenAllNaturalCandidatesLoseTooMuch() {
        val lines = listOf(
            line(1, "e2e4", "e4", cp = 240),
            line(2, "h2h4", "h4", cp = -400),
            line(3, "a2a3", "a3", cp = -500)
        )
        val gm = HumanLikeEngineRanker.rank(startPos, lines, EngineKind.HUMAN_GM, 1500, limit = 2)!!
        assertEquals("e2e4", gm.bestMove)
        assertTrue(gm.suggestions.isNotEmpty())
    }

    @Test
    fun allieGmVetoesUnnaturalMovesInsideTightWinningWindow() {
        val lines = listOf(
            line(1, "h2h4", "h4", cp = 70),   // unnatural flank pawn push
            line(2, "g1f3", "Nf3", cp = 55),  // natural GM development, inside window
            line(3, "e2e4", "e4", cp = 42),   // natural, inside window
            line(4, "a2a3", "a3", cp = -160)  // natural but loses too much → outside window
        )
        val gm2500 = HumanLikeEngineRanker.rank(
            startPos, lines, EngineKind.ALLIE_GM, humanElo = 2500, limit = 3
        )!!
        assertEquals("Allie2.0-GM2500", gm2500.label)
        assertEquals(3, gm2500.depth)
        assertEquals("g1f3", gm2500.bestMove)
        assertTrue(gm2500.suggestions.none { it.move == "h2h4" })
        assertTrue(gm2500.suggestions.none { it.move == "a2a3" })
        assertEquals(EvalScore(EvalType.CP, 70), gm2500.evaluation)
        assertTrue(gm2500.suggestions.first().reason!!.contains("cửa sổ"))

        val clamped = HumanLikeEngineRanker.clampHumanElo(1500, EngineKind.ALLIE_GM)
        assertEquals(2000, clamped)
        assertEquals("Allie2.0-GM2800", EngineKind.ALLIE_GM.modelLabel(4000))
        assertEquals(1300, HumanLikeEngineRanker.clampHumanElo(1300, EngineKind.MAIA))
    }

    @Test
    fun personaSwitchingPreservesUnderlyingEngineInfo() {
        EngineInfoRepository.update("Native SF19 · DOTPROD", "Stockfish dev", isNative = true)
        EngineInfoRepository.setPersona(EngineKind.MAIA, 1600)
        assertEquals("Maia-1600", EngineInfoRepository.current.label)
        assertEquals("Native SF19 · DOTPROD", EngineInfoRepository.current.baseLabel)
        assertTrue(EngineInfoRepository.current.isNative)

        EngineInfoRepository.setPersona(EngineKind.STOCKFISH, 1600)
        assertEquals("Native SF19 · DOTPROD", EngineInfoRepository.current.label)
        assertEquals("", EngineInfoRepository.current.baseLabel)
    }
}
