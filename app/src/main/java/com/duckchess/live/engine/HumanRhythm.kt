package com.duckchess.live.engine

import com.duckchess.live.chess.ChessPosition
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Human-like thinking cadence for the on-device personas (Maia / Allie / Allie 2.0 / GM Human).
 *
 * Real players do not answer in a constant 400ms: they blitz out book and forced moves, slow down
 * in sharp tactical middlegames, and speed up when the clock gets low. This module turns position
 * features + an approximate remaining clock into a deterministic "think plan":
 *   - [ThinkPlan.thinkMs]: total human-like time before the suggestion appears
 *   - [ThinkPlan.searchMs]: search budget handed to the underlying Stockfish NNUE engine
 *   - [ThinkPlan.extraDelayMs]: remainder applied before revealing the arrows
 *
 * The plan always stays well *under* the remaining clock (<= 10–12%), so it never "timestamps"
 * the user or freezes the overlay.
 */
object HumanRhythm {
    data class Config(
        val enabled: Boolean = true,
        val clockRemainingMs: Int = 180_000,
        val maxUserMovetimeMs: Int = 400,
        val personalityElo: Int = 2500
    )

    data class ThinkPlan(
        val thinkMs: Long,
        val searchMs: Int,
        val extraDelayMs: Long,
        val phase: String,
        val reason: String
    )

    private val PIECE_VALUES = mapOf('p' to 1, 'n' to 3, 'b' to 3, 'r' to 5, 'q' to 9, 'k' to 0)

    fun plan(pos: ChessPosition, cfg: Config): ThinkPlan {
        val moves = pos.legalMoves()
        val legalCount = moves.size
        val inCheck = pos.isInCheck()
        val clockMs = cfg.clockRemainingMs.coerceIn(10_000, 3_600_000)
        val clockFactor = (clockMs / 180_000.0).coerceIn(0.32, 1.55)
        val strongFactor = ((cfg.personalityElo - 1100) / 1700.0).coerceIn(0.0, 1.0)

        // Tactical features visible to a human at a glance.
        var captures = 0
        var checks = 0
        var hanging = 0
        for (mv in moves) {
            if (pos.isCapture(mv)) captures++
            if (pos.givesCheck(mv)) checks++
        }
        for (sq in 0 until 64) {
            val piece = pos.pieceAt(sq)
            if (piece == '.' || piece == ' ') continue
            if (piece.isUpperCase() != pos.whiteToMove) continue
            val value = PIECE_VALUES[piece.lowercaseChar()] ?: 0
            if (value < 3) continue
            // Undefended minor/major piece attacked by the opponent = a human-visible hanging piece.
            if (pos.isAttackedBy(sq, !pos.whiteToMove) && !pos.isAttackedBy(sq, pos.whiteToMove)) {
                hanging++
            }
        }
        val totalPieces = java.lang.Long.bitCount(pos.occupiedBitboard)
        val openingBook = pos.fullmoveNumber <= 6 && totalPieces >= 28

        val (baseMs, phase) = when {
            legalCount <= 1 -> 220L to "Nước bắt buộc"
            inCheck -> 380L to "Đối đầu chiếu"
            openingBook && captures == 0 -> 320L to "Khai cuộc quen thuộc"
            else -> {
                val mobilityTerm = ((legalCount - 12) / 28.0).coerceIn(0.0, 1.0)
                val tacticTerm = min(1.0, (captures * 0.35 + checks * 0.45 + hanging * 0.6) / 3.0)
                val pieceTerm = if (totalPieces >= 20) 1.0 else 0.65
                val complexity = (0.22 * mobilityTerm + 0.63 * tacticTerm + 0.15 * pieceTerm).coerceIn(0.0, 1.0)
                val raw = (420L + (complexity * 1650.0).roundToInt()) *
                    clockFactor * (1.12 - 0.20 * strongFactor)
                raw.roundToInt().toLong() to when {
                    complexity >= 0.55 -> "Thế chiến thuật phức tạp"
                    complexity >= 0.25 -> "Thế trung cuộc"
                    else -> "Thế tĩnh lặng"
                }
            }
        }

        // Never spend more than ~10% of the remaining clock (and much less under time pressure).
        val share = if (clockMs <= 15_000) 0.055 else 0.10
        val capMs = (clockMs * share).roundToInt().toLong().coerceIn(160L, 4500L)
        val jitter = ((stableHash(pos.toFen() + "|" + clockMs) % 241) - 120) / 1000.0 // +-12%
        val thinkMs = max(140L, min(baseMs, capMs)).let {
            (it * (1.0 + jitter)).roundToInt().toLong()
        }.coerceIn(140L, capMs)

        val searchMs = min(
            cfg.maxUserMovetimeMs.coerceIn(80, 4000),
            max(80, (thinkMs * 0.85).toInt())
        )
        val extraDelayMs = max(0L, thinkMs - searchMs)
        return ThinkPlan(
            thinkMs = thinkMs,
            searchMs = searchMs,
            extraDelayMs = extraDelayMs,
            phase = phase,
            reason = "$phase · ~${"%.1f".format(Locale.US, thinkMs / 1000.0)}s"
        )
    }

    private fun stableHash(text: String): Long {
        var h = -3750763034362895579L
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            h = (h xor (byte.toLong() and 0xFFL)) * 1099511628211L
        }
        return if (h == Long.MIN_VALUE) 0L else kotlin.math.abs(h)
    }
}
