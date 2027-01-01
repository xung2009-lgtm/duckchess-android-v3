package com.duckchess.live.model

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Selectable analysis personalities backed by the same on-device native engine:
 * - STOCKFISH: full-strength NNUE search (unchanged v3.0 behaviour)
 * - MAIA:      human-like policy ranking (predicts what a player of [humanElo] would play)
 * - ALLIE:     human-aligned policy + shallow tactical search guard (hybrid)
 */
enum class EngineKind(val id: String, val title: String, val description: String) {
    STOCKFISH("stockfish", "Stockfish 19 NNUE", "Phân tích mạnh nhất, chính xác tuyệt đối"),
    MAIA("maia", "Maia · Human-like", "Dự đoán nước đi tự nhiên của người chơi 1100–1900 Elo"),
    ALLIE("allie", "Allie · Human-aligned", "Phong cách người + kiểm tra chiến thuật ngắn"),
    HUMAN_GM("human_gm", "GM Human · Người siêu hay", "Chỉ nước tự nhiên 100%, chọn nước thắng mạnh nhất");

    fun usesHumanElo(): Boolean = this == MAIA || this == ALLIE

    fun modelLabel(humanElo: Int): String {
        val band = ((humanElo - 1100) / 100).coerceIn(0, 8) * 100 + 1100
        return when (this) {
            STOCKFISH -> "Stockfish"
            MAIA -> "Maia-$band"
            ALLIE -> "Allie-$band"
            HUMAN_GM -> "GM Human"
        }
    }

    companion object {
        fun fromId(raw: String?): EngineKind = values().firstOrNull { it.id == raw } ?: STOCKFISH
    }
}

enum class MoveCategory(val wireName: String) {
    BRILLIANT("brilliant"),
    BEST("best"),
    GOOD("good"),
    PREMOVE("premove");
}

enum class EvalType {
    CP,
    MATE
}

/**
 * Score is always normalized from White's point of view (+ favors White, - favors Black).
 */
data class EvalScore(
    val type: EvalType,
    val value: Int
) {
    fun formatText(): String {
        return if (type == EvalType.MATE) {
            if (value >= 0) "M${kotlin.math.abs(value)}" else "-M${kotlin.math.abs(value)}"
        } else {
            val pawns = value / 100.0
            if (value >= 0) String.format(java.util.Locale.US, "+%.1f", pawns)
            else String.format(java.util.Locale.US, "%.1f", pawns)
        }
    }

    fun whiteFraction(): Float {
        if (type == EvalType.MATE) {
            return if (value >= 0) 0.98f else 0.02f
        }
        val clamped = value.coerceIn(-1000, 1000).toDouble()
        return (1.0 / (1.0 + kotlin.math.exp(-clamped / 250.0))).toFloat().coerceIn(0.02f, 0.98f)
    }

    fun whitePercent(): Int = (whiteFraction() * 100f).toInt().coerceIn(2, 98)
}

data class MoveSuggestion(
    val move: String,
    val san: String,
    val category: MoveCategory,
    val evaluation: EvalScore? = null,
    val depth: Int = 0,
    val lossCp: Int = 0,
    val reason: String? = null
) {
    fun promotionPieceChar(): Char? {
        if (move.length < 5) return null
        val ch = move[4].lowercaseChar()
        return if (ch == 'q' || ch == 'n' || ch == 'r' || ch == 'b') ch else null
    }

    fun promotionBadgeLabel(): String? = when (promotionPieceChar()) {
        'q' -> "=Q"
        'n' -> "=N"
        'r' -> "=R"
        'b' -> "=B"
        else -> null
    }

    fun promotionVietnameseLabel(): String? = when (promotionPieceChar()) {
        'q' -> "Phong Hậu"
        'n' -> "Phong Mã"
        'r' -> "Phong Xe"
        'b' -> "Phong Tượng"
        else -> null
    }
}

data class EngineLine(
    val rank: Int,
    val move: String,
    val san: String,
    val evaluation: EvalScore?,
    val depth: Int,
    val pv: List<String>
)

data class AnalysisSnapshot(
    val fen: String,
    val bestMove: String?,
    val bestSan: String?,
    val evaluation: EvalScore?,
    val depth: Int,
    val suggestions: List<MoveSuggestion>,
    val isPremove: Boolean = false,
    val engineLabel: String = ""
)

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun width(): Float = (right - left).coerceAtLeast(0f)
    fun height(): Float = (bottom - top).coerceAtLeast(0f)
}

/**
 * SeekBar mapping for Stockfish strength:
 * - progress 0..37 -> 1320..3170 (step 50)
 * - progress 38    -> 3190 (Stockfish's maximum UCI_LimitStrength UCI_Elo)
 * - progress 39    -> null (Unrestricted full strength: UCI_LimitStrength = false)
 */
object EloScale {
    const val MIN_ELO = 1320
    const val MAX_LIMITED_ELO = 3190
    const val STEP = 50
    const val LEGACY_STUCK_MAX_ELO = 3170
    const val STEP_3170 = (LEGACY_STUCK_MAX_ELO - MIN_ELO) / STEP
    const val STEP_3190 = STEP_3170 + 1
    const val MAX_PROGRESS = STEP_3190 + 1

    fun eloForProgress(progress: Int): Int? {
        val p = progress.coerceIn(0, MAX_PROGRESS)
        return when {
            p >= MAX_PROGRESS -> null
            p == STEP_3190 -> MAX_LIMITED_ELO
            else -> (MIN_ELO + p * STEP).coerceIn(MIN_ELO, MAX_LIMITED_ELO)
        }
    }

    fun progressForElo(elo: Int?): Int {
        if (elo == null) return MAX_PROGRESS
        return when {
            elo >= MAX_LIMITED_ELO -> STEP_3190
            elo <= MIN_ELO -> 0
            else -> ((elo - MIN_ELO) / STEP).coerceIn(0, STEP_3170)
        }
    }

    fun formatLabel(elo: Int?): String = if (elo == null) "Tối đa (~3600+)" else "$elo"
}

data class LiveSettings(
    val elo: Int? = null, // null = Max strength, else 1320..3190 (Stockfish strength)
    val engineKind: EngineKind = EngineKind.STOCKFISH,
    val humanElo: Int = 1500, // 1100..1900 step 100 (Maia / Allie human style)
    val movetimeMs: Int = 400,
    val moveCount: Int = 3,
    val whiteOpeningKey: String = "",
    val blackOpeningKey: String = "",
    val arrowOpacityPercent: Int = 88,
    val showOverlayArrows: Boolean = true,
    val showOverlayEvalBar: Boolean = true,
    val inAppChessUrl: String = "https://www.chess.com/play/online"
) {
    fun requiresEngineReanalysis(previous: LiveSettings?): Boolean {
        if (previous == null) return true
        return elo != previous.elo ||
            engineKind != previous.engineKind ||
            humanElo != previous.humanElo ||
            movetimeMs != previous.movetimeMs ||
            moveCount != previous.moveCount ||
            whiteOpeningKey != previous.whiteOpeningKey ||
            blackOpeningKey != previous.blackOpeningKey
    }
}

data class LiveStatusSnapshot(
    val serviceRunning: Boolean = false,
    val hasProjection: Boolean = false,
    val inAppModeActive: Boolean = false,
    val isProtectedBlackFrame: Boolean = false,
    val isModalOccluded: Boolean = false,
    val fen: String = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
    val boardFen: String = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR",
    val orientation: String = "white",
    val whiteToMove: Boolean = true,
    val fullmoveNumber: Int = 1,
    val lastMoveUci: String? = null,
    val checkSquare: String? = null,
    val statusMessage: String = "Mở Web Cờ trong app hoặc bật Khung nổi để phân tích trực tiếp",
    val analysis: AnalysisSnapshot? = null,
    val learnedThemeCount: Int = 0,
    val boardNormRect: NormalizedRect? = null
)

interface LiveStateListener {
    fun onStateChanged(snapshot: LiveStatusSnapshot)
}

object LiveStateRepository {
    @Volatile
    var current: LiveStatusSnapshot = LiveStatusSnapshot()
        private set

    @Volatile
    var isMainActivityVisible: Boolean = false
        private set

    @Volatile
    var onMainActivityVisibilityChanged: ((Boolean) -> Unit)? = null

    private val themeClearListeners = CopyOnWriteArrayList<() -> Unit>()

    private val listeners = CopyOnWriteArrayList<LiveStateListener>()

    fun addThemeClearListener(listener: () -> Unit) {
        themeClearListeners.addIfAbsent(listener)
    }

    fun removeThemeClearListener(listener: () -> Unit) {
        themeClearListeners.remove(listener)
    }

    fun notifyThemesCleared() {
        update { it.copy(learnedThemeCount = 0) }
        for (cb in themeClearListeners) {
            cb.invoke()
        }
    }

    fun setMainActivityVisible(visible: Boolean) {
        if (isMainActivityVisible != visible) {
            isMainActivityVisible = visible
            onMainActivityVisibilityChanged?.invoke(visible)
        }
    }

    fun addListener(listener: LiveStateListener) {
        listeners.addIfAbsent(listener)
        listener.onStateChanged(current)
    }

    fun removeListener(listener: LiveStateListener) {
        listeners.remove(listener)
    }

    @Synchronized
    fun update(transform: (LiveStatusSnapshot) -> LiveStatusSnapshot) {
        val next = transform(current)
        current = next
        for (listener in listeners) {
            listener.onStateChanged(next)
        }
    }
}
