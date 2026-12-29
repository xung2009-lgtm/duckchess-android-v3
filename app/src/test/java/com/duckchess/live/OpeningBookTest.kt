package com.duckchess.live

import com.duckchess.live.chess.ChessPosition
import com.duckchess.live.chess.OpeningBook
import com.duckchess.live.model.EvalScore
import com.duckchess.live.model.EvalType
import com.duckchess.live.model.MoveCategory
import com.duckchess.live.model.MoveSuggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningBookTest {
    @Test
    fun allWhiteAndBlackOpeningLinesAre100PercentLegal() {
        for ((key, lines) in OpeningBook.allWhiteLines()) {
            for (line in lines) {
                var pos = ChessPosition.start()
                for (uci in line) {
                    val mv = pos.parseUciMove(uci)
                    assertNotNull("Illegal move $uci in White opening '$key' at ${pos.toFen()}", mv)
                    pos = pos.applyMove(mv!!)
                }
            }
        }
        for ((key, lines) in OpeningBook.allBlackLines()) {
            for (line in lines) {
                var pos = ChessPosition.start()
                for (uci in line) {
                    val mv = pos.parseUciMove(uci)
                    assertNotNull("Illegal move $uci in Black opening '$key' at ${pos.toFen()}", mv)
                    pos = pos.applyMove(mv!!)
                }
            }
        }
        assertEquals(26, OpeningBook.WHITE_OPENINGS.size)
        assertEquals(22, OpeningBook.BLACK_OPENINGS.size)
    }

    @Test
    fun warningOpeningsAndTrollMovesWork() {
        assertTrue("alien_gambit" in OpeningBook.WARNING_OPENING_KEYS)
        assertTrue("alien_gambit_nd2" in OpeningBook.WARNING_OPENING_KEYS)
        assertTrue("bongcloud" in OpeningBook.WARNING_OPENING_KEYS)
        assertTrue("dog_gambit" in OpeningBook.WARNING_OPENING_KEYS)

        val afterE4E5 = ChessPosition.start().applyUci("e2e4")!!.applyUci("e7e5")!!
        val bongMoves = OpeningBook.preferredOpeningMoves(afterE4E5, "bongcloud")
        assertTrue("Expected e1e2 for Bongcloud, got $bongMoves", "e1e2" in bongMoves)

        val afterC3D5 = ChessPosition.start().applyUci("c2c3")!!.applyUci("d7d5")!!
        val dogMoves2 = OpeningBook.preferredOpeningMoves(afterC3D5, "dog_gambit")
        assertTrue("Expected b1a3 for Dog Gambit, got $dogMoves2", "b1a3" in dogMoves2)
    }

    @Test
    fun alienGambit3Nd2AndAllCanonicalTrapsWork() {
        // 3.Nd2 prefix picks b1d2 while 3.Nc3 picks b1c3
        var pos3 = ChessPosition.start()
        for (u in listOf("e2e4", "c7c6", "d2d4", "d7d5")) pos3 = pos3.applyUci(u)!!
        assertEquals(listOf("b1c3"), OpeningBook.preferredOpeningMoves(pos3, "alien_gambit"))
        assertEquals(listOf("b1d2"), OpeningBook.preferredOpeningMoves(pos3, "alien_gambit_nd2"))

        // 7...Qd5?! -> 8.Bc4!! Queen Trap, then 8...Qxc4?? -> 9.Ne5+! wins Queen
        var posQd5 = pos3
        for (u in listOf("b1d2", "d5e4", "d2e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "d8d5")) {
            posQd5 = posQd5.applyUci(u)!!
        }
        assertEquals(listOf("f1c4"), OpeningBook.preferredOpeningMoves(posQd5, "alien_gambit_nd2"))
        assertEquals(listOf("f1c4"), OpeningBook.preferredOpeningMoves(posQd5, "alien_gambit"))
        val afterQxc4 = posQd5.applyUci("f1c4")!!.applyUci("d5c4")!!
        assertEquals(listOf("f3e5"), OpeningBook.preferredOpeningMoves(afterQxc4, "alien_gambit_nd2"))

        // 7...Bf5 8.Ne5+ Ke6?? 9.Bc4+ Nd5 10.Qe2!! -> Qe8 11.g4! Bh7 12.Nxc6+ Kd7 13.Ne5+ Kc7 14.Bxd5
        var posKe6 = pos3
        for (u in listOf("b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "c8f5", "f3e5", "f7e6")) {
            posKe6 = posKe6.applyUci(u)!!
        }
        assertEquals(listOf("f1c4"), OpeningBook.preferredOpeningMoves(posKe6, "alien_gambit"))
        posKe6 = posKe6.applyUci("f1c4")!!.applyUci("f6d5")!!
        assertEquals(listOf("d1e2"), OpeningBook.preferredOpeningMoves(posKe6, "alien_gambit"))
        posKe6 = posKe6.applyUci("d1e2")!!.applyUci("d8e8")!!
        assertEquals(listOf("g2g4"), OpeningBook.preferredOpeningMoves(posKe6, "alien_gambit"))
        posKe6 = posKe6.applyUci("g2g4")!!.applyUci("f5h7")!!
        assertEquals(listOf("e5c6"), OpeningBook.preferredOpeningMoves(posKe6, "alien_gambit"))

        // 4...Nd7 5.Ng5 h6?? -> 6.Ne6!!
        var posNd7 = pos3
        for (u in listOf("b1c3", "d5e4", "c3e4", "b8d7", "e4g5", "h7h6")) {
            posNd7 = posNd7.applyUci(u)!!
        }
        assertEquals(listOf("g5e6"), OpeningBook.preferredOpeningMoves(posNd7, "alien_gambit"))

        // 4...Bf5 5.Ng5 Bg6 -> 6.h4! (no 6.Nxf7?? Bxf7 blunder)
        var posBg6 = pos3
        for (u in listOf("b1c3", "d5e4", "c3e4", "c8f5", "e4g5", "f5g6")) {
            posBg6 = posBg6.applyUci(u)!!
        }
        assertEquals(listOf("h2h4"), OpeningBook.preferredOpeningMoves(posBg6, "alien_gambit"))
        assertFalse(OpeningBook.preferredOpeningMoves(posBg6, "alien_gambit").first().endsWith("f7"))

        // Forced checkmate from Stockfish NEVER overridden by slower book move
        var posEndTrap = ChessPosition.start()
        for (u in listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "c8f5", "f3e5", "f7g8", "f1c4", "e7e6", "g2g4", "f5h7")) {
            posEndTrap = posEndTrap.applyUci(u)!!
        }
        val mateOverride = OpeningBook.applyOpeningPreference(
            posEndTrap,
            listOf(
                MoveSuggestion("c4e6", "Bxe6+", MoveCategory.BRILLIANT, EvalScore(EvalType.MATE, 2), depth = 16),
                MoveSuggestion("d1e2", "Qe2", MoveCategory.GOOD, EvalScore(EvalType.CP, 120), depth = 16)
            ),
            "alien_gambit"
        )
        assertEquals("c4e6", mateOverride[0].move)

        // Post-book Tal search params boost multipv >= 4 even if user picked 1 arrow
        var lateAlien = ChessPosition.start()
        for (u in listOf("e2e4", "c7c6", "d2d4", "d7d5", "b1c3", "d5e4", "c3e4", "g8f6", "e4g5", "h7h6", "g5f7", "e8f7", "g1f3", "e7e6", "f1c4", "f8e7", "f3e5", "f7g8", "e5g6", "h8h7", "d1e2", "b8a6")) {
            lateAlien = lateAlien.applyUci(u)!!
        }
        val searchParams = OpeningBook.recommendedSearchParams(lateAlien, "alien_gambit", userMovetimeMs = 400, userMoveCount = 1, isPlayerTurn = true)
        assertTrue(searchParams.multipv >= 4)
        assertTrue(searchParams.movetimeMs >= 650)
    }
}
