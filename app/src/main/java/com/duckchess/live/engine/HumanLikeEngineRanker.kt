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
    const val CLASSIC_MAX_HUMAN_ELO = 1900 // Maia / Allie classic human rating band
    const val MAX_HUMAN_ELO = 2800         // Allie 2.0 Strong Human (GM) band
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

    fun clampHumanElo(elo: Int): Int = EngineKind.MAIA.clampHumanElo(elo)

    fun clampHumanElo(elo: Int, kind: EngineKind): Int = kind.clampHumanElo(elo)

    fun rank(
        pos: ChessPosition,
        stockfishLines: List<EngineLine>,
        kind: EngineKind,
        humanElo: Int,
        limit: Int = 3
    ): PersonaResult? {
        if (stockfishLines.isEmpty()) return null
        if (kind == EngineKind.HUMAN_GM) return rankHumanGm(pos, stockfishLines, limit)
        if (kind == EngineKind.ALLIE_GM) return rankAllieGm(pos, stockfishLines, humanElo, limit)
        if (kind == EngineKind.STOCKFISH) return null
        val elo = clampHumanElo(humanElo)
        val skill = (elo - MIN_HUMAN_ELO).toDouble() / (CLASSIC_MAX_HUMAN_ELO - MIN_HUMAN_ELO)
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
        if (hangsPieceForNothing(pos, move, moverIsWhite, capturedValue)) {
            bonus -= 0.85 + 0.90 * skill
        }

        // Deterministic tie-break jitter (same position + same Elo always predicts the same move).
        val jitter = (stableHash(positionKey + "|" + line.move + "|" + elo) % 1000) / 1000.0 - 0.5
        bonus += jitter * (0.32 * (1.0 - skill) + 0.06)
        return bonus
    }

    private fun capturedValueOf(pos: ChessPosition, move: ChessPosition.Move): Double {
        val captured = pos.pieceAt(move.to)
        return when {
            captured != '.' && captured != ' ' -> PIECE_VALUES[captured.lowercaseChar()] ?: 0.0
            pos.isCapture(move) -> 1.0
            else -> 0.0
        }
    }

    private fun hangsPieceForNothing(
        pos: ChessPosition,
        move: ChessPosition.Move,
        moverIsWhite: Boolean,
        capturedValue: Double
    ): Boolean {
        val movedValue = PIECE_VALUES[pos.pieceAt(move.from).lowercaseChar()] ?: 0.0
        if (movedValue < 3.0 || capturedValue >= movedValue - 0.5) return false
        val after = pos.applyMove(move)
        val defended = after.isAttackedBy(move.to, moverIsWhite)
        return after.legalMoves().any { reply ->
            if (reply.to != move.to || !after.isCapture(reply)) return@any false
            val attackerValue = PIECE_VALUES[after.pieceAt(reply.from).lowercaseChar()] ?: 9.0
            !defended || attackerValue < movedValue - 0.5
        }
    }

    /**
     * GM Human: hard-veto the "computer-looking" moves a strong human would almost never play,
     * then pick the objectively strongest move among the natural candidates (~within 1 pawn of
     * Stockfish #1). This is how strong human GMs actually play: principled, natural, yet winning.
     */
    private fun rankHumanGm(
        pos: ChessPosition,
        stockfishLines: List<EngineLine>,
        limit: Int
    ): PersonaResult? {
        val candidates = stockfishLines
            .filter { it.move.isNotEmpty() && pos.parseUciMove(it.move) != null }
            .distinctBy { it.move }
        if (candidates.isEmpty()) return null

        val relativeScores = candidates.map { relativeCp(pos, it.evaluation) }
        val bestCp = relativeScores.maxOrNull() ?: 0.0
        val bestIdx = relativeScores.indices.maxByOrNull { relativeScores[it] } ?: 0
        val positionKey = pos.toFen()

        data class GmCandidate(
            val line: EngineLine,
            val relativeCp: Double,
            val gapCp: Double,
            val natural: Boolean,
            val style: Double
        )

        val scored = candidates.mapIndexed { idx, line ->
            val gap = max(0.0, bestCp - relativeScores[idx])
            GmCandidate(
                line = line,
                relativeCp = relativeScores[idx],
                gapCp = gap,
                natural = !isUnnaturalForGm(pos, line),
                style = humanStyleBonus(pos, line, skill = 1.0, elo = 1900, positionKey = positionKey)
            )
        }

        // Strict: only human-natural moves within ~1 pawn of Stockfish's best move.
        val strict = scored.filter { it.natural && it.gapCp <= 95.0 }
        val pool = when {
            strict.isNotEmpty() -> strict
            else -> {
                val safe = scored.filter { it.gapCp <= 220.0 }
                if (safe.isNotEmpty()) safe else scored
            }
        }
        val ordered = pool.sortedWith(
            compareByDescending<GmCandidate> { it.relativeCp + 12.0 * it.style.coerceIn(-1.0, 1.0) }
                .thenBy { it.line.rank }
        )
        val chosen = ordered.take(limit.coerceIn(1, MAX_PERSONA_SUGGESTIONS))
        val suggestions = chosen.mapIndexed { index, item ->
            val lossCp = item.gapCp.roundToInt().coerceAtLeast(0)
            MoveSuggestion(
                move = item.line.move,
                san = item.line.san,
                category = if (index == 0) MoveCategory.BEST else MoveCategory.GOOD,
                evaluation = item.line.evaluation,
                depth = 2,
                lossCp = lossCp,
                reason = "GM Human · nước người tự nhiên · ${if (lossCp <= 15) "ngang máy" else "-${lossCp}cp"}"
            )
        }
        return PersonaResult(
            suggestions = suggestions,
            bestMove = suggestions.firstOrNull()?.move,
            bestSan = suggestions.firstOrNull()?.san,
            evaluation = candidates[bestIdx].evaluation,
            depth = 2,
            label = EngineKind.HUMAN_GM.modelLabel(1900),
            topProbability = 1.0
        )
    }

    /**
     * Allie 2.0 · Strong Human: human-aligned policy + "a bit of search" (Allie 2.2S idea).
     * A strong GM almost never plays computer-only moves, yet cannot afford a real loss of
     * objective advantage. So we hard-veto unnatural moves and keep only candidates inside a
     * tight winning window (50cp at 2000 Elo down to ~26cp at 2800 Elo), then prefer the most
     * natural move among them.
     */
    private fun rankAllieGm(
        pos: ChessPosition,
        stockfishLines: List<EngineLine>,
        humanElo: Int,
        limit: Int
    ): PersonaResult? {
        val candidates = stockfishLines
            .filter { it.move.isNotEmpty() && pos.parseUciMove(it.move) != null }
            .distinctBy { it.move }
        if (candidates.isEmpty()) return null

        val relativeScores = candidates.map { relativeCp(pos, it.evaluation) }
        val bestCp = relativeScores.maxOrNull() ?: 0.0
        val bestIdx = relativeScores.indices.maxByOrNull { relativeScores[it] } ?: 0
        val elo = EngineKind.ALLIE_GM.clampHumanElo(humanElo)
        val windowCp = (50.0 - (elo - 2000) * 0.03).coerceIn(20.0, 50.0)
        val positionKey = pos.toFen()

        data class AllieGmCandidate(
            val line: EngineLine,
            val relativeCp: Double,
            val gapCp: Double,
            val natural: Boolean,
            val style: Double
        )

        val scored = candidates.mapIndexed { idx, line ->
            AllieGmCandidate(
                line = line,
                relativeCp = relativeScores[idx],
                gapCp = max(0.0, bestCp - relativeScores[idx]),
                natural = !isUnnaturalForGm(pos, line),
                style = humanStyleBonus(pos, line, skill = 1.0, elo = 1900, positionKey = positionKey)
            )
        }

        val strict = scored.filter { it.natural && it.gapCp <= windowCp }
        val pool = when {
            strict.isNotEmpty() -> strict
            else -> {
                val naturalSafe = scored.filter { it.natural && it.gapCp <= 120.0 }
                if (naturalSafe.isNotEmpty()) naturalSafe else listOf(scored[bestIdx])
            }
        }
        val ordered = pool.sortedWith(
            compareByDescending<AllieGmCandidate> { it.relativeCp + 18.0 * it.style.coerceIn(-1.0, 1.0) }
                .thenByDescending { it.relativeCp }
                .thenBy { it.line.rank }
        )
        val chosen = ordered.take(limit.coerceIn(1, MAX_PERSONA_SUGGESTIONS))
        val modelName = EngineKind.ALLIE_GM.modelLabel(elo)
        val windowLabel = windowCp.roundToInt()
        val suggestions = chosen.mapIndexed { index, item ->
            val lossCp = item.gapCp.roundToInt().coerceAtLeast(0)
            MoveSuggestion(
                move = item.line.move,
                san = item.line.san,
                category = if (index == 0) MoveCategory.BEST else MoveCategory.GOOD,
                evaluation = item.line.evaluation,
                depth = 3,
                lossCp = lossCp,
                reason = "$modelName · tự nhiên kiểu GM · " +
                    "${if (lossCp == 0) "ngang máy" else "-${lossCp}cp"} (cửa sổ ${windowLabel}cp)"
            )
        }
        return PersonaResult(
            suggestions = suggestions,
            bestMove = suggestions.firstOrNull()?.move,
            bestSan = suggestions.firstOrNull()?.san,
            evaluation = candidates[bestIdx].evaluation,
            depth = 3,
            label = modelName,
            topProbability = 1.0
        )
    }

    private fun isUnnaturalForGm(pos: ChessPosition, line: EngineLine): Boolean {
        val move = pos.parseUciMove(line.move) ?: return true
        if (pos.isInCheck()) return false // Forced check evasions are always human.
        val piece = pos.pieceAt(move.from)
        val kind = piece.lowercaseChar()
        val moverIsWhite = pos.whiteToMove
        val fromRank = move.from shr 3
        val toRank = move.to shr 3
        val fromFile = move.from and 7
        val toFile = move.to and 7
        val homeRank = if (moverIsWhite) 0 else 7
        val homePawnRank = if (moverIsWhite) 1 else 6
        val moveNo = pos.fullmoveNumber
        val capturedValue = capturedValueOf(pos, move)
        val givesCheck = pos.givesCheck(move)

        // Underpromotions (except rare forced cases) are engine-only curiosities.
        if (move.promotion != '\u0000' && move.promotion.lowercaseChar() != 'q') return true

        // A strong human does not throw the queen out early, do rook lifts, or walk the king.
        if (kind == 'q' && moveNo <= 8 && capturedValue == 0.0 && !givesCheck) return true
        if (kind == 'r' && moveNo <= 16 && fromRank == homeRank && capturedValue == 0.0 && !givesCheck) return true
        if (kind == 'k' && abs(toFile - fromFile) != 2 && moveNo <= 25 && capturedValue == 0.0 && !givesCheck) return true

        // Flank pawn double-pushes in the opening (a4/h4/g4/b4, a3/h3/g3/b3) look computer-generated.
        if (kind == 'p' && fromRank == homePawnRank && abs(toRank - fromRank) == 2 &&
            fromFile in setOf(0, 1, 6, 7) && moveNo <= 10 && capturedValue == 0.0
        ) {
            return true
        }

        // Retreating a freshly developed knight/bishop to its back rank in the opening is unnatural.
        if ((kind == 'n' || kind == 'b') && toRank == homeRank && moveNo <= 12 &&
            capturedValue == 0.0 && !givesCheck
        ) {
            return true
        }

        // Never recommend a move that simply hangs a minor/major piece for free.
        return hangsPieceForNothing(pos, move, moverIsWhite, capturedValue)
    }

    private fun stableHash(text: String): Long {
        var h = -3750763034362895579L // FNV-1a 64-bit offset basis (signed)
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            h = (h xor (byte.toLong() and 0xFFL)) * 1099511628211L
        }
        return if (h == Long.MIN_VALUE) 0L else kotlin.math.abs(h)
    }
}
