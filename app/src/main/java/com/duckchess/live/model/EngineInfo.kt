package com.duckchess.live.model

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Shared, lightweight source of truth for the engine currently backing the analyzer.
 * Updated when the native/WASM/ASM worker identifies itself via UCI `id name` or
 * during native NNUE extraction.
 */
object EngineInfoRepository {
    data class EngineInfo(
        val label: String = "Đang nạp engine…",
        val rawName: String = "",
        val isFallback: Boolean = false,
        val isNative: Boolean = false,
        val fallbackReason: String = "",
        val simdTag: String = "",
        val nnueName: String = "",
        val engineKind: EngineKind = EngineKind.STOCKFISH,
        val humanElo: Int = 1500,
        val baseLabel: String = ""
    )

    @Volatile
    var current: EngineInfo = EngineInfo()
        private set

    private val listeners = CopyOnWriteArrayList<(EngineInfo) -> Unit>()

    fun update(
        label: String,
        rawName: String = "",
        isFallback: Boolean = false,
        isNative: Boolean = false,
        fallbackReason: String = "",
        simdTag: String = "",
        nnueName: String = "",
        engineKind: EngineKind = current.engineKind,
        humanElo: Int = current.humanElo
    ) {
        val effectiveLabel = if (engineKind == EngineKind.STOCKFISH) {
            label
        } else {
            engineKind.modelLabel(humanElo)
        }
        val next = EngineInfo(
            label = effectiveLabel,
            rawName = rawName,
            isFallback = isFallback,
            isNative = isNative,
            fallbackReason = fallbackReason,
            simdTag = simdTag,
            nnueName = nnueName,
            engineKind = engineKind,
            humanElo = humanElo,
            baseLabel = if (engineKind == EngineKind.STOCKFISH) "" else label
        )
        current = next
        for (listener in listeners) {
            listener(next)
        }
    }

    /** Switches the displayed personality without restarting the underlying native engine. */
    fun setPersona(engineKind: EngineKind, humanElo: Int) {
        val cur = current
        if (cur.engineKind == engineKind && cur.humanElo == humanElo) return
        update(
            label = cur.baseLabel.ifEmpty { cur.label },
            rawName = cur.rawName,
            isFallback = cur.isFallback,
            isNative = cur.isNative,
            fallbackReason = cur.fallbackReason,
            simdTag = cur.simdTag,
            nnueName = cur.nnueName,
            engineKind = engineKind,
            humanElo = humanElo
        )
    }

    fun addListener(listener: (EngineInfo) -> Unit) {
        listeners.addIfAbsent(listener)
        listener(current)
    }

    fun removeListener(listener: (EngineInfo) -> Unit) {
        listeners.remove(listener)
    }

    fun fromUciName(
        raw: String,
        isNative: Boolean = false,
        simdTag: String = "",
        nnueName: String = ""
    ): EngineInfo {
        val name = raw.trim()
        val upper = name.uppercase()
        val isDev = upper.contains("DEV")
        val version = if (isDev) "" else {
            Regex("(\\d+(?:\\.\\d+)*)").find(name)?.value?.removeSuffix(".0") ?: ""
        }
        val tag = when {
            isDev -> "SF Dev"
            version.isNotEmpty() -> "SF$version"
            else -> ""
        }
        val isFallback = !isNative && !upper.contains("WASM") &&
            (upper.contains("ASM.JS") || Regex("\\bASM\\b").containsMatchIn(upper))
        val cleanSimd = simdTag.trim()
        val cleanNnue = nnueName.trim().removeSuffix(".nnue")
        val label = when {
            isNative -> {
                val base = if (tag.isEmpty()) "Native Stockfish" else "Native $tag"
                when {
                    cleanSimd.isNotEmpty() && cleanNnue.isNotEmpty() -> "$base · $cleanSimd ($cleanNnue)"
                    cleanSimd.isNotEmpty() -> "$base · $cleanSimd"
                    cleanNnue.isNotEmpty() -> "$base ($cleanNnue)"
                    else -> base
                }
            }
            isFallback -> if (tag.isEmpty()) "Stockfish ASM (dự phòng)" else "$tag ASM (dự phòng)"
            upper.contains("LITE") -> if (tag.isEmpty()) "Stockfish Lite WASM" else "$tag Lite WASM"
            upper.contains("WASM") -> if (tag.isEmpty()) "Stockfish Full WASM" else "$tag Full WASM"
            else -> name.ifEmpty { "Stockfish" }
        }
        return EngineInfo(
            label = label,
            rawName = name,
            isFallback = isFallback,
            isNative = isNative,
            simdTag = cleanSimd,
            nnueName = nnueName.trim()
        )
    }
}
