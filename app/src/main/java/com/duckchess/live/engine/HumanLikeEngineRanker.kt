package com.duckchess.live.engine

import com.duckchess.live.chess.ChessPosition
import com.duckchess.live.model.EngineKind
import com.duckchess.live.model.EngineLine
import com.duckchess.live.model.EvalScore
import com.duckchess.live.model.MoveCategory
import com.duckchess.live.model.MoveSuggestion
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * On-device human-like engines sharing the native Stockfish NNUE candidate generator.
 *
 * Maia and Allie (CSSLab / UofT & CMU human-aligned chess models) are large neural networks
 * trained to predict human moves. Their full checkpoints cannot ship inside an Android APK,
 * so this module implements compact, deterministic, 100% offline policy models inspired by
 * their two distinct behaviours:
 *
 * - [EngineKind.MAIA]: a human move policy over Stockfish MultiPV candidates. It scores
 *   natural human preferences (development, castling, simple captures, checks) and applies
 *   an Elo-dependent temperature so lower-rated players tolerate larger objective loss.
 * - [EngineKind.ALLIE]: a human-aligned policy combined with a shallow search guard
 *   ("a bit of search"), pruning candidates that lose too much material/tactically.
 *
 * Both stay fully legal because every candidate originates from the UCI engine's PV list.
 */
object HumanLikeEngineRanker {
    const val MIN_HUMAN_ELO = 1100
    const val MAX_HUMAN_ELO = 1900
    const val HUMAN_ELO_STEP = 100
    const val DEFAULT_HUMAN_ELO = 1500
    const val MAX_PERSONA_SUGGESTIONS = 4

    data class PersonaResult(
        val suggestions: List<MoveSuggestion>,
        val bestMove: String?,
        val bestSan: String?,
        val evaluation: EvalScore?,
        val depth: Int,
        val label: String,
        val topProbability: Double
    )

    private data class ScoredLine(
        val line: EngineLine,
        val relativeCp: Double,
        val gapCp: Double,
        val logit: Double,
        val probability: Double
    )

    private val PIECE_VALUES = mapOf(
        'p' to 1.0,
        'n' to 3.0,
        'b' to 3.1,
        'r' to 5.0,
        'q' to 9.0,
        'k' to 0.0
    )

    fun clampHumanElo(elo: Int): Int {
        val stepped = ((elo - MIN_HUMAN_ELO) / HUMAN_ELO_STEP).coerceIn(0, 8) * HUMAN_ELO_STEP + MIN_HUMAN_ELO
        return stepped.coerceIn(MIN_HUMAN_ELO, MAX_HUMAN_ELO)
    }

    fun rank(
        pos: ChessPosition,
        stockfishLines: List<EngineLine>,
        kind: EngineKind,
        humanElo: Int,
        limit: Int = 3
    ): PersonaResult? {
        if (kind == EngineKind.STOCKFISH || stockfishLines.isEmpty()) return null
        val elo = clampHumanElo(humanElo)
        val skill = (elo - MIN_HUMAN_ELO).toDouble() / (MAX_HUMAN_ELO - MIN_HUMAN_ELO)
        val candidates = stockfishLines
            .filter { it.move.isNotEmpty() && pos.parseUciMove(it.move) != null }
            .distinctBy { it.move }
        if (candidates.isEmpty()) return null

        val relativeScores = candidates.map { relativeCp(pos, it.evaluation) }
        val bestCp = relativeScores.maxOrNull() ?: 0.0
        val temperature = 0.55 + (1.0 - skill) * 0.85
        val positionKey = pos.toFen()

        val humanLogits = candidates.mapIndexed { idx, line ->
            val gap = max(0.0, bestCp - relativeScores[idx])
            val qualityTerm = -gap / (150.0 + (1.0 - skill) * 450.0)
            val styleTerm = humanStyleBonus(pos, line, skill, elo, positionKey)
            qualityTerm + styleTerm
        }
        val humanProbs = softmax(humanLogits, temperature)

        val scored = ArrayList<ScoredLine>(candidates.size)
        for (idx in candidates.indices) {
            val line = candidates[idx]
            val cp = relativeScores[idx]
            val gap = max(0.0, bestCp - cp)
            scored.add(
                ScoredLine(
                    line = line,
                    relativeCp = cp,
                    gapCp = gap,
                    logit = humanLogits[idx],
                    probability = humanProbs[idx]
                )
            )
        }

        val isAllie = kind == EngineKind.ALLIE
        val finalLogits = if (isAllie) {
            // Allie = human-aligned prior + "a bit of search" (bounded value guidance).
            scored.map { item ->
                val searchTerm = -min(2.2, item.gapCp / 130.0)
                0.62 * (item.logit / temperature) + 0.38 * searchTerm
            }
        } else {
            scored.map { it.logit / temperature }
        }
        val finalProbs = softmax(finalLogits, temperature = 1.0)

        val ranked = scored.mapIndexed { idx, item -> item.copy(probability = finalProbs[idx]) }
            .sortedWith(
                compareByDescending<ScoredLine> { it.probability }
                    .thenByDescending { it.relativeCp }
                    .thenBy { it.line.rank }
            )

        // Blunder guard: stronger for Allie (search) and for higher-rated human profiles.
        val maxGapCp = if (isAllie) {
            180.0 + (1.0 - skill) * 180.0
        } else {
            260.0 + (1.0 - skill) * 340.0
        }
        val allowed = ranked.filter { it.gapCp <= maxGapCp }
        val chosen = (if (allowed.isNotEmpty()) allowed else ranked)
            .take(limit.coerceIn(1, MAX_PERSONA_SUGGESTIONS))

        val modelName = kind.modelLabel(elo)
        val bestIdx = relativeScores.indices.maxByOrNull { relativeScores[it] } ?: 0
        val referenceEval = candidates[bestIdx].evaluation
        val depth = if (isAllie) 2 else 1

        val suggestions = chosen.mapIndexed { index, item ->
            val pct = (item.probability * 100.0).roundToInt().coerceIn(1, 99)
            val lossCp = item.gapCp.roundToInt().coerceAtLeast(0)
            val lossTxt = if (lossCp == 0) "ngang máy" else "-${lossCp}cp"
            val reason = if (isAllie) {
                "$modelName · $pct% người chọn · $lossTxt (đã lọc sai lầm)"
            } else {
                "$modelName · $pct% người chọn · $lossTxt"
            }
            MoveSuggestion(
                move = item.line.move,
                san = item.line.san,
                category = if (index == 0) MoveCategory.BEST else MoveCategory.GOOD,
                evaluation = item.line.evaluation,
                depth = depth,
                lossCp = lossCp,
                reason = reason
            )
        }
        return PersonaResult(
            suggestions = suggestions,
            bestMove = suggestions.firstOrNull()?.move,
            bestSan = suggestions.firstOrNull()?.san,
            evaluation = referenceEval,
            depth = depth,
            label = modelName,
            topProbability = chosen.firstOrNull()?.probability ?: 0.0
        )
    }

    internal fun relativeCp(pos: ChessPosition, eval: EvalScore?): Double {
        val score = MoveQualityClassifier.scoreForSideToMove(pos, eval) ?: return 0.0
        return when {
            score >= 90_000 -> 2_000.0
            score <= -90_000 -> -2_000.0
            else -> score.coerceIn(-2_000, 2_000).toDouble()
        }
    }

    internal fun softmax(logits: List<Double>, temperature: Double): List<Double> {
        if (logits.isEmpty()) return emptyList()
        val t = temperature.coerceAtLeast(0.05)
        val maxLogit = logits.maxOrNull() ?: 0.0
        val exps = logits.map { exp(((it - maxLogit) / t).coerceIn(-30.0, 0.0)) }
        val sum = exps.sum()
        if (sum <= 0.0) return List(logits.size) { 1.0 / logits.size }
        return exps.map { it / sum }
    }

    private fun humanStyleBonus(
        pos: ChessPosition,
        line: EngineLine,
        skill: Double,
        elo: Int,
        positionKey: String
    ): Double {
        val move = pos.parseUciMove(line.move) ?: return 0.0
        val piece = pos.pieceAt(move.from)
        if (piece == '.' || piece == ' ') return 0.0
        val kind = piece.lowercaseChar()
        val moverIsWhite = pos.whiteToMove
        val fromRank = move.from shr 3
        val toRank = move.to shr 3
        val fromFile = move.from and 7
        val toFile = move.to and 7
        val homeRank = if (moverIsWhite) 0 else 7
        val isOpening = pos.fullmoveNumber <= 14
        val naturalWeight = 1.25 - skill * 0.65

        var bonus = 0.0

        //Humans develop knights & bishops off the back rank, castle early, and push center pawns.
        if (isOpening) {
            when (kind) {
                'n', 'b' -> if (fromRank == homeRank && abs(toRank - homeRank) >= 2) {
                    bonus += (if (kind == 'n') 0.45 else 0.35) * naturalWeight
                }
                'p' -> {
                    val isCentralPawn = fromFile in 3..4 && abs(toRank - fromRank) >= 1 &&
                        ((moverIsWhite && toRank == 3) || (!moverIsWhite && toRank == 4))
                    if (isCentralPawn) bonus += 0.35 * naturalWeight
                }
                'k' -> if (abs(toFile - fromFile) == 2) {
                    bonus += 0.60 * naturalWeight
                }
                'q' -> if (pos.fullmoveNumber <= 8) bonus -= 0.50 * naturalWeight
                'r' -> if (abs(toFile - fromFile) != 2) bonus -= 0.25 * naturalWeight
            }
        }

        // Simple captures and immediate checks are far more attractive to human players.
        val captured = pos.pieceAt(move.to)
        val capturedValue = when {
            captured != '.' && captured != ' ' -> PIECE_VALUES[captured.lowercaseChar()] ?: 0.0
            pos.isCapture(move) -> 1.0
            else -> 0.0
        }
        val movedValue = PIECE_VALUES[kind] ?: 0.0
        if (capturedValue > 0.0) {
            bonus += when {
                capturedValue > movedValue -> 0.45 + 0.20 * (1.0 - skill)
                capturedValue >= movedValue - 0.5 -> 0.18 + 0.15 * (1.0 - skill)
                else -> -0.15
            }
        }
        if (pos.givesCheck(move)) {
            bonus += 0.18 + 0.14 * (1.0 - skill)
        }
        when (move.promotion) {
            'q', 'Q' -> bonus += 0.45
            '\u0000' -> {}
            else -> bonus -= 0.55 * (1.0 - skill)
        }

        // Detect obviously hanging moved pieces (1-ply human blunder awareness).
        if (movedValue >= 3.0) {
            val after = pos.applyMove(move)
            val defended = after.isAttackedBy(move.to, moverIsWhite)
            val losingCapture = after.legalMoves().any { reply ->
                if (reply.to != move.to || !after.isCapture(reply)) return@any false
                val attacker = after.pieceAt(reply.from)
                val attackerValue = PIECE_VALUES[attacker.lowercaseChar()] ?: 9.0
                !defended || attackerValue < movedValue - 0.5
            }
            if (losingCapture && capturedValue < movedValue - 0.5) {
                bonus -= 0.85 + 0.90 * skill
            }
        }

        // Deterministic tie-break jitter (same position + same Elo always predicts the same move).
        val jitter = (stableHash(positionKey + "|" + line.move + "|" + elo) % 1000) / 1000.0 - 0.5
        bonus += jitter * (0.32 * (1.0 - skill) + 0.06)
        return bonus
    }

    private fun stableHash(text: String): Long {
        var h = -3750763034362895579L // FNV-1a 64-bit offset basis (signed)
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            h = (h xor (byte.toLong() and 0xFFL)) * 1099511628211L
        }
        return if (h == Long.MIN_VALUE) 0L else kotlin.math.abs(h)
    }
}
