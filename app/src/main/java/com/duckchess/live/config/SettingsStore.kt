package com.duckchess.live.config

import android.content.Context
import android.content.SharedPreferences
import com.duckchess.live.model.EloScale
import com.duckchess.live.model.EngineKind
import com.duckchess.live.model.LiveSettings
import com.duckchess.live.model.LiveStateRepository
import com.duckchess.live.security.UrlSecurityValidator
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

interface SettingsListener {
    fun onSettingsChanged(settings: LiveSettings)
}

class SettingsStore private constructor(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("duckchess_live_prefs", Context.MODE_PRIVATE)
    private val listeners = CopyOnWriteArrayList<SettingsListener>()

    @Volatile
    var settings: LiveSettings = load()
        private set

    private fun load(): LiveSettings {
        val rawStoredElo = prefs.getInt(KEY_ELO, 3200)
        val resolvedRawElo = if (!prefs.getBoolean(KEY_ELO_3170_MIGRATED, false)) {
            val fixed = if (rawStoredElo == EloScale.LEGACY_STUCK_MAX_ELO) 3200 else rawStoredElo
            prefs.edit()
                .putBoolean(KEY_ELO_3170_MIGRATED, true)
                .putInt(KEY_ELO, fixed)
                .apply()
            fixed
        } else {
            rawStoredElo
        }
        val rawElo = resolvedRawElo.coerceIn(EloScale.MIN_ELO, 3200)
        val rawStoredUrl = prefs.getString(KEY_IN_APP_URL, DEFAULT_IN_APP_URL)
        val safeUrl = UrlSecurityValidator.sanitizeUserChessUrl(rawStoredUrl)?.persistedSafeUrl
            ?: DEFAULT_IN_APP_URL
        val kind = EngineKind.fromId(prefs.getString(KEY_ENGINE_KIND, EngineKind.STOCKFISH.id))
        val storedHumanElo = prefs.getInt(KEY_HUMAN_ELO, 1500)
        return LiveSettings(
            elo = if (rawElo >= 3200) null else rawElo.coerceIn(EloScale.MIN_ELO, EloScale.MAX_LIMITED_ELO),
            engineKind = kind,
            humanElo = kind.clampHumanElo(storedHumanElo),
            humanRhythmEnabled = prefs.getBoolean(KEY_HUMAN_RHYTHM, true),
            clockRemainingMs = prefs.getInt(KEY_CLOCK_REMAINING_MS, 180_000).coerceIn(30_000, 1_800_000),
            movetimeMs = prefs.getInt(KEY_MOVETIME_MS, 400).coerceIn(100, 30_000),
            moveCount = prefs.getInt(KEY_MOVE_COUNT, 3).coerceIn(1, 4),
            whiteOpeningKey = prefs.getString(KEY_WHITE_OPENING, "") ?: "",
            blackOpeningKey = prefs.getString(KEY_BLACK_OPENING, "") ?: "",
            arrowOpacityPercent = prefs.getInt(KEY_ARROW_OPACITY, 88).coerceIn(20, 100),
            showOverlayArrows = prefs.getBoolean(KEY_SHOW_ARROWS, true),
            showOverlayEvalBar = prefs.getBoolean(KEY_SHOW_EVAL_BAR, true),
            inAppChessUrl = safeUrl
        )
    }

    fun update(transform: (LiveSettings) -> LiveSettings): LiveSettings {
        val rawNext = transform(settings)
        val safePersistedUrl = UrlSecurityValidator.sanitizeUserChessUrl(rawNext.inAppChessUrl)?.persistedSafeUrl
            ?: DEFAULT_IN_APP_URL
        val next = rawNext.copy(inAppChessUrl = safePersistedUrl)
        settings = next
        prefs.edit()
            .putInt(KEY_ELO, next.elo ?: 3200)
            .putString(KEY_ENGINE_KIND, next.engineKind.id)
            .putInt(KEY_HUMAN_ELO, next.engineKind.clampHumanElo(next.humanElo))
            .putBoolean(KEY_HUMAN_RHYTHM, next.humanRhythmEnabled)
            .putInt(KEY_CLOCK_REMAINING_MS, next.clockRemainingMs.coerceIn(30_000, 1_800_000))
            .putInt(KEY_MOVETIME_MS, next.movetimeMs)
            .putInt(KEY_MOVE_COUNT, next.moveCount)
            .putString(KEY_WHITE_OPENING, next.whiteOpeningKey)
            .putString(KEY_BLACK_OPENING, next.blackOpeningKey)
            .putInt(KEY_ARROW_OPACITY, next.arrowOpacityPercent)
            .putBoolean(KEY_SHOW_ARROWS, next.showOverlayArrows)
            .putBoolean(KEY_SHOW_EVAL_BAR, next.showOverlayEvalBar)
            .putString(KEY_IN_APP_URL, safePersistedUrl)
            .apply()
        for (l in listeners) {
            l.onSettingsChanged(next)
        }
        return next
    }

    fun addListener(listener: SettingsListener) {
        listeners.addIfAbsent(listener)
        listener.onSettingsChanged(settings)
    }

    fun removeListener(listener: SettingsListener) {
        listeners.remove(listener)
    }

    companion object {
        private const val KEY_ELO = "analysis_elo"
        private const val KEY_ELO_3170_MIGRATED = "analysis_elo_3170_migrated"
        private const val KEY_ENGINE_KIND = "analysis_engine_kind"
        private const val KEY_HUMAN_ELO = "analysis_human_elo"
        private const val KEY_HUMAN_RHYTHM = "analysis_human_rhythm"
        private const val KEY_CLOCK_REMAINING_MS = "analysis_clock_remaining_ms"
        private const val KEY_MOVETIME_MS = "analysis_movetime_ms"
        private const val KEY_MOVE_COUNT = "display_move_count"
        private const val KEY_WHITE_OPENING = "opening_white"
        private const val KEY_BLACK_OPENING = "opening_black"
        private const val KEY_ARROW_OPACITY = "display_arrow_opacity"
        private const val KEY_SHOW_ARROWS = "display_show_arrows"
        private const val KEY_SHOW_EVAL_BAR = "display_show_eval_bar"
        private const val KEY_IN_APP_URL = "in_app_chess_url"
        private const val DEFAULT_IN_APP_URL = "https://www.chess.com/play/online"
        const val THEME_BANK_FILENAME = "theme_bank_v1.json"

        fun clearLearnedThemesOnDisk(context: Context) {
            try {
                File(context.applicationContext.filesDir, THEME_BANK_FILENAME).delete()
            } catch (_: Throwable) {
            }
            LiveStateRepository.notifyThemesCleared()
        }

        @Volatile
        private var instance: SettingsStore? = null

        fun get(context: Context): SettingsStore {
            return instance ?: synchronized(this) {
                instance ?: SettingsStore(context).also { instance = it }
            }
        }
    }
}
