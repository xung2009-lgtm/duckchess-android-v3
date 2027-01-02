package com.duckchess.live.engine

import android.content.Context
import android.os.Build
import com.duckchess.live.chess.ChessPosition
import com.duckchess.live.config.SettingsStore
import com.duckchess.live.model.AnalysisSnapshot
import com.duckchess.live.model.EngineKind
import com.duckchess.live.model.EngineInfoRepository
import com.duckchess.live.model.EngineLine
import com.duckchess.live.model.EvalScore
import com.duckchess.live.model.EvalType
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * DroidFish-style native Stockfish UCI engine running directly via ProcessBuilder on
 * libstockfish.so / libstockfish_nosimd.so (-DNNUE_EMBEDDING_OFF) with external NNUE
 * network files in filesDir/engine/ loaded via `setoption name EvalFile value <path>`.
 *
 * Automatically falls back to WebViewStockfishEngine (SF19 Lite WASM / ASM.js) when
 * native binaries or the external NNUE file are unavailable, and FallbackTacticalEngine
 * as last resort.
 */
class StockfishUciEngine(private val context: Context) {
    private data class AnalysisCacheKey(
        val fen: String,
        val movetimeMs: Int,
        val multipv: Int,
        val elo: Int?,
        val engineKind: EngineKind = EngineKind.STOCKFISH,
        val humanElo: Int = HumanLikeEngineRanker.DEFAULT_HUMAN_ELO
    )

    private val executor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(8),
        { r -> Thread(r, "duckchess-stockfish").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    private val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "duckchess-stockfish-watchdog").apply { isDaemon = true }
    }

    @Volatile
    private var wasmEngineInitialized = false
    private val wasmEngine by lazy {
        wasmEngineInitialized = true
        WebViewStockfishEngine(context)
    }
    private val fallback = FallbackTacticalEngine()
    private val generation = AtomicLong(0L)

    private val engineReloadListener: () -> Unit = {
        generation.incrementAndGet()
        synchronized(cacheLock) {
            analysisCache.clear()
        }
        nativeFailed = false
        configuredElo = Int.MIN_VALUE
        configuredWasmSkill = -1
        pendingWasmBestMoves = 0
        consecutiveWasmTimeouts = 0
        destroyProcess()
        if (wasmEngineInitialized) {
            wasmEngine.resetForReload()
        }
    }

    init {
        EngineUpdateManager.addReloadListener(engineReloadListener)
        val initial = SettingsStore.get(context).settings
        EngineInfoRepository.setPersona(initial.engineKind, initial.humanElo)
        EngineInfoRepository.update(
            EngineUpdateManager.displayName(context),
            "Stockfish ${EngineUpdateManager.installedVersion(context)}"
        )
    }

    private val cacheLock = Any()
    private val analysisCache = object : LinkedHashMap<AnalysisCacheKey, AnalysisSnapshot>(96, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AnalysisCacheKey, AnalysisSnapshot>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    private val processLock = Any()
    private val writeLock = Any()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var reader: BufferedReader? = null

    @Volatile
    private var writer: BufferedWriter? = null

    @Volatile
    private var nativeFailed = false
    private var configuredElo: Int? = Int.MIN_VALUE
    private var configuredWasmSkill: Int = -1
    private var pendingNativeBestMoves: Int = 0
    private var pendingWasmBestMoves: Int = 0
    private var consecutiveWasmTimeouts: Int = 0

    @Volatile
    private var nativeSearchActive = false

    @Volatile
    private var wasmSearchActive = false

    private fun getCachedAnalysis(key: AnalysisCacheKey): AnalysisSnapshot? {
        synchronized(cacheLock) {
            return analysisCache[key]
        }
    }

    private fun putCachedAnalysis(key: AnalysisCacheKey, snapshot: AnalysisSnapshot) {
        synchronized(cacheLock) {
            analysisCache[key] = snapshot
        }
    }

    fun stopCurrentSearch() {
        generation.incrementAndGet()
        requestActiveSearchStop()
    }

    private fun requestActiveSearchStop() {
        if (nativeSearchActive) {
            sendCommand("stop")
        }
        if (wasmSearchActive) {
            wasmEngine.sendCommand("stop")
        }
    }

    fun analyzeAsync(
        pos: ChessPosition,
        movetimeMs: Int,
        multipv: Int,
        elo: Int?,
        engineKind: EngineKind = EngineKind.STOCKFISH,
        humanElo: Int = HumanLikeEngineRanker.DEFAULT_HUMAN_ELO,
        onResult: (AnalysisSnapshot) -> Unit
    ) {
        val reqGen = generation.incrementAndGet()
        requestActiveSearchStop()
        try {
            executor.execute {
                if (reqGen != generation.get()) return@execute
                val result = analyzeSync(pos, movetimeMs, multipv, elo, reqGen, engineKind, humanElo)
                if (reqGen == generation.get()) {
                    onResult(result)
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    fun analyzeSync(
        pos: ChessPosition,
        movetimeMs: Int,
        multipv: Int,
        elo: Int?,
        reqGen: Long = generation.get(),
        engineKind: EngineKind = EngineKind.STOCKFISH,
        humanElo: Int = HumanLikeEngineRanker.DEFAULT_HUMAN_ELO
    ): AnalysisSnapshot {
        val requestedPv = multipv.coerceIn(1, MAX_PERSONA_SUGGESTIONS)
        val resolvedHumanElo = HumanLikeEngineRanker.clampHumanElo(humanElo, engineKind)
        EngineInfoRepository.setPersona(engineKind, resolvedHumanElo)
        val clampedCacheMovetime = movetimeMs.coerceIn(50, 30_000)
        val cacheKey = AnalysisCacheKey(
            pos.toFen(), clampedCacheMovetime, requestedPv, elo, engineKind, resolvedHumanElo
        )
        getCachedAnalysis(cacheKey)?.let { return it }

        if (!nativeFailed && ensureStarted()) {
            try {
                return runUciSearch(pos, movetimeMs, requestedPv, elo, reqGen, cacheKey, engineKind, resolvedHumanElo)
            } catch (_: Exception) {
                destroyProcess()
                nativeFailed = true
            }
        } else {
            nativeFailed = true
        }

        val wasReady = wasmEngine.isReady
        if (wasmEngine.ensureStarted()) {
            if (!wasReady) {
                configuredWasmSkill = -1
                pendingWasmBestMoves = 0
                consecutiveWasmTimeouts = 0
            }
            try {
                val result = runWasmUciSearch(
                    pos, movetimeMs, requestedPv, elo, reqGen, cacheKey, engineKind, resolvedHumanElo
                )
                consecutiveWasmTimeouts = 0
                return result
            } catch (e: Exception) {
                consecutiveWasmTimeouts++
                val fatalError = !wasmEngine.isReady || e is WasmEngineFatalException
                if (fatalError || consecutiveWasmTimeouts >= 2) {
                    consecutiveWasmTimeouts = 0
                    configuredWasmSkill = -1
                    pendingWasmBestMoves = 0
                    wasmEngine.destroy()
                }
            }
        }
        EngineInfoRepository.update("Tactical Fallback", "FallbackTacticalEngine", isFallback = true)
        return fallback.analyze(pos, clampedCacheMovetime, requestedPv)
    }

    private enum class StartAttemptResult {
        SUCCESS,
        BINARY_FAILED,
        NNUE_FAILED
    }

    private fun ensureStarted(): Boolean {
        val existing = synchronized(processLock) { process }
        if (existing != null) {
            val ready = synchronized(processLock) {
                existing.isAlive && writer != null && reader != null
            }
            if (ready) {
                return true
            }
            destroyProcess()
        }

        val candidates = NativeEngineManager.detectCandidates(context)
        if (candidates.isEmpty()) return false

        val nativeMeta = NativeEngineManager.readNativeMeta(context)
        val needsExternalNnue = nativeMeta?.nnueEmbedded != true
        var nnueRes = if (needsExternalNnue) {
            NativeEngineManager.ensureNnueReady(context)
        } else {
            null
        }
        if (needsExternalNnue && nnueRes == null) {
            // In Lite Native mode without a downloaded .nnue yet, wait for EngineUpdateManager
            // rather than booting a -DNNUE_EMBEDDING_OFF binary without weights.
            return false
        }

        val engineDir = EngineUpdateManager.engineDir(context)
        if (!engineDir.exists()) {
            engineDir.mkdirs()
        }

        var sawNnueFailure = false
        for (candidate in candidates) {
            when (startNativeCandidate(candidate, engineDir, nnueRes)) {
                StartAttemptResult.SUCCESS -> return true
                StartAttemptResult.NNUE_FAILED -> sawNnueFailure = true
                StartAttemptResult.BINARY_FAILED -> {}
            }
        }

        if (sawNnueFailure && nnueRes != null && nnueRes.isDownloadedUpdate) {
            // Self-heal if an updated NNUE on disk became corrupted or incompatible:
            // discard the downloaded NNUE and restore the APK-bundled network.
            if (NativeEngineManager.discardDownloadedNnue(context)) {
                nnueRes = NativeEngineManager.ensureNnueReady(context)
                if (nnueRes != null) {
                    for (candidate in candidates) {
                        if (startNativeCandidate(candidate, engineDir, nnueRes) == StartAttemptResult.SUCCESS) {
                            return true
                        }
                    }
                }
            }
        }
        return false
    }

    private fun startNativeCandidate(
        candidate: NativeEngineManager.BinaryCandidate,
        engineDir: java.io.File,
        nnueRes: NativeEngineManager.NnueResolution?
    ): StartAttemptResult {
        val bin = candidate.file
        if (!bin.exists()) return StartAttemptResult.BINARY_FAILED
        if (!bin.canExecute()) {
            bin.setExecutable(true)
        }
        return try {
            val pb = ProcessBuilder(bin.absolutePath)
            pb.directory(engineDir)
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val r = BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8))
            val w = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8))
            synchronized(processLock) {
                process = proc
                reader = r
                writer = w
                pendingNativeBestMoves = 0
            }

            sendCommand("uci")
            var gotUciOk = false
            var rawUciName = "Stockfish"
            var supportsEvalFile = false
            val uciDeadline = System.currentTimeMillis() + 6_000L
            withNativeWatchdog(proc, uciDeadline) {
                while (System.currentTimeMillis() < uciDeadline) {
                    val line = readBoundedNativeLine(r, uciDeadline) ?: break
                    val trimmed = line.trim()
                    if (trimmed.startsWith("id name ")) {
                        rawUciName = trimmed.removePrefix("id name ").trim()
                    } else if (trimmed.startsWith("option name EvalFile ")) {
                        supportsEvalFile = true
                    } else if (trimmed == "uciok") {
                        gotUciOk = true
                        break
                    }
                }
            }
            if (!gotUciOk) {
                destroyProcess()
                return StartAttemptResult.BINARY_FAILED
            }

            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val hashMb = NativeEngineManager.recommendedHashMb(context)
            sendCommand("setoption name Threads value $threads")
            sendCommand("setoption name Hash value $hashMb")
            if (nnueRes != null && supportsEvalFile) {
                sendCommand("setoption name EvalFile value ${nnueRes.file.absolutePath}")
            }

            if (!awaitNativeReady(proc, r, 12_000L)) {
                destroyProcess()
                return StartAttemptResult.NNUE_FAILED
            }

            // Confirm NNUE weights actually pass Network::verify() on first node before serving searches.
            if (nnueRes != null && !verifyNativeNnueLoaded(proc, r, 8_000L)) {
                destroyProcess()
                return StartAttemptResult.NNUE_FAILED
            }

            val nnueLabel = nnueRes?.fileName ?: "embedded"
            val info = EngineInfoRepository.fromUciName(
                raw = rawUciName,
                isNative = true,
                simdTag = candidate.simdTag,
                nnueName = nnueLabel
            )
            EngineInfoRepository.update(
                label = info.label,
                rawName = info.rawName,
                isFallback = false,
                isNative = true,
                simdTag = info.simdTag,
                nnueName = info.nnueName
            )
            configuredElo = Int.MIN_VALUE
            StartAttemptResult.SUCCESS
        } catch (_: Exception) {
            destroyProcess()
            StartAttemptResult.BINARY_FAILED
        }
    }

    private fun verifyNativeNnueLoaded(proc: Process, r: BufferedReader, timeoutMs: Long): Boolean {
        sendCommand("position startpos")
        sendCommand("go nodes 1")
        val deadline = System.currentTimeMillis() + timeoutMs
        return withNativeWatchdog(proc, deadline) {
            var ok = false
            while (System.currentTimeMillis() < deadline) {
                val line = readBoundedNativeLine(r, deadline) ?: break
                if (NativeEngineManager.containsNnueError(line)) {
                    break
                }
                if (line.startsWith("bestmove ")) {
                    ok = true
                    break
                }
            }
            ok
        }
    }

    private inline fun <T> withNativeWatchdog(proc: Process, deadlineMs: Long, block: () -> T): T {
        val guard = armNativeWatchdog(proc, deadlineMs)
        return try {
            block()
        } finally {
            guard?.cancel(false)
        }
    }

    private fun armNativeWatchdog(expectedProc: Process, deadlineMs: Long): ScheduledFuture<*>? {
        val delayMs = (deadlineMs - System.currentTimeMillis() + 50L).coerceAtLeast(1L)
        return try {
            watchdog.schedule({
                val cur = synchronized(processLock) { process }
                if (cur === expectedProc) {
                    destroyProcess()
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            null
        }
    }

    private fun readBoundedNativeLine(r: BufferedReader, deadlineMs: Long): String? {
        if (System.currentTimeMillis() >= deadlineMs) {
            throw IOException("Native Stockfish read deadline exceeded")
        }
        val sb = StringBuilder(128)
        var sawAnyChar = false
        var overflowed = false
        var discarded = 0
        while (true) {
            val ch = r.read()
            if (ch == -1) {
                if (!sawAnyChar) return null
                return if (overflowed) "" else sb.toString()
            }
            sawAnyChar = true
            if (ch == '\n'.code) {
                return if (overflowed) "" else sb.toString()
            }
            if (ch == '\r'.code) {
                continue
            }
            if (!overflowed) {
                if (sb.length < MAX_UCI_LINE_LEN) {
                    sb.append(ch.toChar())
                } else {
                    overflowed = true
                    sb.setLength(0)
                }
            } else {
                discarded++
                if ((discarded and 0xFF) == 0 && System.currentTimeMillis() >= deadlineMs) {
                    throw IOException("Native Stockfish oversized line deadline exceeded")
                }
            }
        }
    }

    private fun runUciSearch(
        pos: ChessPosition,
        movetimeMs: Int,
        multipv: Int,
        elo: Int?,
        reqGen: Long,
        cacheKey: AnalysisCacheKey,
        engineKind: EngineKind,
        humanElo: Int
    ): AnalysisSnapshot {
        val legalCount = pos.legalMoves().size
        if (legalCount == 0) {
            val eval = if (pos.isInCheck()) {
                EvalScore(EvalType.MATE, if (pos.whiteToMove) -1 else 1)
            } else {
                EvalScore(EvalType.CP, 0)
            }
            return AnalysisSnapshot(pos.toFen(), null, null, eval, 0, emptyList())
        }

        val (proc, r) = synchronized(processLock) {
            val p = process ?: throw IOException("Native Stockfish process unavailable")
            val rd = reader ?: throw IOException("Native Stockfish reader unavailable")
            p to rd
        }

        if (pendingNativeBestMoves > 0) {
            sendCommand("stop")
            val drainDeadline = System.currentTimeMillis() + 1800L
            withNativeWatchdog(proc, drainDeadline) {
                while (pendingNativeBestMoves > 0 && System.currentTimeMillis() < drainDeadline) {
                    val line = readBoundedNativeLine(r, drainDeadline)
                        ?: throw IOException("Native Stockfish stream closed during drain")
                    if (line.startsWith("bestmove ")) {
                        pendingNativeBestMoves = (pendingNativeBestMoves - 1).coerceAtLeast(0)
                    }
                }
            }
            if (pendingNativeBestMoves > 0) {
                throw IOException("Native Stockfish failed to drain pending bestmove")
            }
        }

        if (!awaitNativeReady(proc, r, 2500L)) {
            throw IOException("Native Stockfish failed isready sync")
        }

        if (elo != configuredElo) {
            if (elo == null) {
                sendCommand("setoption name UCI_LimitStrength value false")
                sendCommand("setoption name Skill Level value 20")
            } else {
                val clamped = elo.coerceIn(1320, 3190)
                sendCommand("setoption name UCI_LimitStrength value true")
                sendCommand("setoption name UCI_Elo value $clamped")
            }
            configuredElo = elo
        }

        val requestedEnginePv = if (engineKind == EngineKind.STOCKFISH) multipv else max(multipv, MAX_PERSONA_CANDIDATES)
        val searchPv = if (requestedEnginePv >= 1 && legalCount >= 2) {
            max(2, requestedEnginePv).coerceIn(1, min(MAX_MULTIPV, legalCount))
        } else {
            requestedEnginePv.coerceIn(1, min(MAX_MULTIPV, legalCount))
        }
        sendCommand("setoption name MultiPV value $searchPv")
        sendCommand("position fen ${pos.toFen()}")
        val clampedMovetime = movetimeMs.coerceIn(50, 30_000)
        nativeSearchActive = true
        var sentStop = false
        try {
            pendingNativeBestMoves++
            sendCommand("go movetime $clampedMovetime")

            val pvMap = HashMap<Int, EngineLine>()
            val turnSign = if (pos.whiteToMove) 1 else -1
            var bestMove: String? = null
            var gotBestMove = false
            val timeoutAt = System.currentTimeMillis() + clampedMovetime + 3000L

            withNativeWatchdog(proc, timeoutAt) {
                while (System.currentTimeMillis() < timeoutAt) {
                    if (!sentStop && reqGen != generation.get()) {
                        sendCommand("stop")
                        sentStop = true
                    }
                    val line = readBoundedNativeLine(r, timeoutAt) ?: break
                    if (NativeEngineManager.containsNnueError(line)) {
                        throw IOException("Native Stockfish NNUE error: $line")
                    }
                    if (line.startsWith("info ") && line.contains(" pv ")) {
                        val parsed = parseInfoLine(pos, line, turnSign)
                        if (parsed != null) {
                            pvMap[parsed.rank] = parsed
                        }
                    } else if (line.startsWith("bestmove ")) {
                        pendingNativeBestMoves = (pendingNativeBestMoves - 1).coerceAtLeast(0)
                        gotBestMove = true
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 2 && parts[1] != "(none)") {
                            bestMove = pos.parseUciMove(parts[1])?.uci()
                        }
                        break
                    }
                }
            }

            if (!gotBestMove && pvMap.isEmpty()) {
                throw IOException("Native Stockfish terminated before producing analysis")
            }

            return finalizeSnapshot(
                pos, pvMap, bestMove, gotBestMove, multipv,
                engineKind, humanElo, reqGen, sentStop, cacheKey
            )
        } finally {
            nativeSearchActive = false
        }
    }

    private fun awaitNativeReady(proc: Process, r: BufferedReader, timeoutMs: Long): Boolean {
        sendCommand("isready")
        val deadline = System.currentTimeMillis() + timeoutMs
        return withNativeWatchdog(proc, deadline) {
            var ok = false
            while (System.currentTimeMillis() < deadline) {
                val line = readBoundedNativeLine(r, deadline) ?: break
                if (NativeEngineManager.containsNnueError(line)) {
                    break
                }
                if (line.startsWith("bestmove ")) {
                    pendingNativeBestMoves = (pendingNativeBestMoves - 1).coerceAtLeast(0)
                }
                if (line.trim() == "readyok") {
                    ok = true
                    break
                }
            }
            ok
        }
    }

    private fun awaitWasmReady(timeoutMs: Long): Boolean {
        wasmEngine.sendCommand("isready")
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            when (val ev = wasmEngine.pollEvent(100L)) {
                null -> continue
                is WebViewStockfishEngine.EngineEvent.Error -> return false
                WebViewStockfishEngine.EngineEvent.Booted -> continue
                is WebViewStockfishEngine.EngineEvent.UciLine -> {
                    val line = ev.text
                    if (line.startsWith("bestmove ")) {
                        pendingWasmBestMoves = (pendingWasmBestMoves - 1).coerceAtLeast(0)
                    }
                    if (line.trim() == "readyok") return true
                }
            }
        }
        return false
    }

    private fun runWasmUciSearch(
        pos: ChessPosition,
        movetimeMs: Int,
        multipv: Int,
        elo: Int?,
        reqGen: Long,
        cacheKey: AnalysisCacheKey,
        engineKind: EngineKind,
        humanElo: Int
    ): AnalysisSnapshot {
        val legalCount = pos.legalMoves().size
        if (legalCount == 0) {
            val eval = if (pos.isInCheck()) {
                EvalScore(EvalType.MATE, if (pos.whiteToMove) -1 else 1)
            } else {
                EvalScore(EvalType.CP, 0)
            }
            return AnalysisSnapshot(pos.toFen(), null, null, eval, 0, emptyList())
        }

        if (pendingWasmBestMoves > 0) {
            wasmEngine.sendCommand("stop")
            val drainDeadline = System.currentTimeMillis() + 1800L
            while (pendingWasmBestMoves > 0 && System.currentTimeMillis() < drainDeadline) {
                when (val ev = wasmEngine.pollEvent(80L)) {
                    null -> continue
                    is WebViewStockfishEngine.EngineEvent.Error -> throw WasmEngineFatalException(ev.reason)
                    WebViewStockfishEngine.EngineEvent.Booted -> continue
                    is WebViewStockfishEngine.EngineEvent.UciLine -> {
                        if (ev.text.startsWith("bestmove ")) {
                            pendingWasmBestMoves = (pendingWasmBestMoves - 1).coerceAtLeast(0)
                        }
                    }
                }
            }
            if (pendingWasmBestMoves > 0) {
                throw IOException("WASM Stockfish failed to drain pending bestmove")
            }
        }

        if (!awaitWasmReady(15_000L)) {
            throw WasmEngineFatalException("WASM Stockfish failed isready sync")
        }
        if (pendingWasmBestMoves == 0) {
            wasmEngine.clearPendingEvents()
        }

        val targetSkill = if (elo == null) {
            20
        } else {
            (((elo.coerceIn(1320, 3190) - 1320) * 19) / (3190 - 1320)).coerceIn(0, 19)
        }
        if (targetSkill != configuredWasmSkill) {
            wasmEngine.sendCommand("setoption name Skill Level value $targetSkill")
            configuredWasmSkill = targetSkill
        }

        val requestedEnginePv = if (engineKind == EngineKind.STOCKFISH) multipv else max(multipv, MAX_PERSONA_CANDIDATES)
        val searchPv = if (requestedEnginePv >= 1 && legalCount >= 2) {
            max(2, requestedEnginePv).coerceIn(1, min(MAX_MULTIPV, legalCount))
        } else {
            requestedEnginePv.coerceIn(1, min(MAX_MULTIPV, legalCount))
        }
        wasmEngine.sendCommand("setoption name MultiPV value $searchPv")
        wasmEngine.sendCommand("position fen ${pos.toFen()}")
        val clampedMovetime = movetimeMs.coerceIn(80, 30_000)
        wasmSearchActive = true
        var sentStop = false
        try {
            pendingWasmBestMoves++
            wasmEngine.sendCommand("go movetime $clampedMovetime")

            val pvMap = HashMap<Int, EngineLine>()
            val turnSign = if (pos.whiteToMove) 1 else -1
            var bestMove: String? = null
            var gotBestMove = false
            val timeoutAt = System.currentTimeMillis() + clampedMovetime + 2800L

            while (System.currentTimeMillis() < timeoutAt) {
                if (!sentStop && reqGen != generation.get()) {
                    wasmEngine.sendCommand("stop")
                    sentStop = true
                }
                val ev = wasmEngine.pollEvent(100L) ?: continue
                when (ev) {
                    is WebViewStockfishEngine.EngineEvent.Error -> throw WasmEngineFatalException(ev.reason)
                    WebViewStockfishEngine.EngineEvent.Booted -> continue
                    is WebViewStockfishEngine.EngineEvent.UciLine -> {
                        val line = ev.text
                        if (line.startsWith("info ") && line.contains(" pv ")) {
                            val parsed = parseInfoLine(pos, line, turnSign)
                            if (parsed != null) {
                                pvMap[parsed.rank] = parsed
                            }
                        } else if (line.startsWith("bestmove ")) {
                            pendingWasmBestMoves = (pendingWasmBestMoves - 1).coerceAtLeast(0)
                            gotBestMove = true
                            val parts = line.split(Regex("\\s+"))
                            if (parts.size >= 2 && parts[1] != "(none)") {
                                bestMove = pos.parseUciMove(parts[1])?.uci()
                            }
                            break
                        }
                    }
                }
            }

            if (!gotBestMove && pvMap.isEmpty()) {
                throw IOException("WASM Stockfish timed out")
            }

            return finalizeSnapshot(
                pos, pvMap, bestMove, gotBestMove, multipv,
                engineKind, humanElo, reqGen, sentStop, cacheKey
            )
        } finally {
            wasmSearchActive = false
        }
    }

    private fun finalizeSnapshot(
        pos: ChessPosition,
        pvMap: Map<Int, EngineLine>,
        bestMove: String?,
        gotBestMove: Boolean,
        multipv: Int,
        engineKind: EngineKind,
        humanElo: Int,
        reqGen: Long,
        sentStop: Boolean,
        cacheKey: AnalysisCacheKey
    ): AnalysisSnapshot {
        val persona = if (engineKind != EngineKind.STOCKFISH) {
            HumanLikeEngineRanker.rank(
                pos = pos,
                stockfishLines = pvMap.entries.sortedBy { it.key }.map { it.value },
                kind = engineKind,
                humanElo = humanElo,
                limit = multipv
            )
        } else {
            null
        }
        val snapshot = if (persona != null) {
            AnalysisSnapshot(
                fen = pos.toFen(),
                bestMove = persona.bestMove,
                bestSan = persona.bestSan,
                evaluation = persona.evaluation,
                depth = persona.depth,
                suggestions = persona.suggestions,
                engineLabel = EngineInfoRepository.current.label
            )
        } else {
            buildSnapshotFromPvMap(pos, pvMap, bestMove, multipv)
        }
        if (!sentStop && gotBestMove && reqGen == generation.get() && snapshot.bestMove != null) {
            putCachedAnalysis(cacheKey, snapshot)
        }
        return snapshot
    }

    private fun buildSnapshotFromPvMap(
        pos: ChessPosition,
        pvMap: Map<Int, EngineLine>,
        bestMove: String?,
        multipv: Int
    ): AnalysisSnapshot {
        val ordered = pvMap.entries.sortedBy { it.key }.map { it.value }
        val suggestions = MoveQualityClassifier.buildMoveSuggestions(pos, ordered)
            .take(multipv.coerceIn(1, MAX_MULTIPV))
        val top = ordered.firstOrNull()
        val validatedBestMoveObj = bestMove?.let { pos.parseUciMove(it) }
            ?: top?.move?.let { pos.parseUciMove(it) }
        val chosenBest = validatedBestMoveObj?.uci()
        val chosenSan = validatedBestMoveObj?.let { pos.toSan(it) }

        return AnalysisSnapshot(
            fen = pos.toFen(),
            bestMove = chosenBest,
            bestSan = chosenSan,
            evaluation = top?.evaluation,
            depth = top?.depth ?: 0,
            suggestions = suggestions,
            engineLabel = EngineInfoRepository.current.label
        )
    }

    private fun parseInfoLine(pos: ChessPosition, line: String, turnSign: Int): EngineLine? {
        if (line.length > MAX_UCI_LINE_LEN) return null
        val tokens = line.trim().split(' ')
        var depth = 0
        var multipv = 1
        var eval: EvalScore? = null
        var pvStart = -1
        var i = 1
        while (i < tokens.size) {
            when (tokens[i]) {
                "depth" -> if (i + 1 < tokens.size) {
                    depth = (tokens[i + 1].toIntOrNull() ?: depth).coerceIn(0, MAX_DEPTH)
                    i++
                }
                "multipv" -> if (i + 1 < tokens.size) {
                    multipv = (tokens[i + 1].toIntOrNull() ?: 1).coerceIn(1, MAX_MULTIPV)
                    i++
                }
                "score" -> if (i + 2 < tokens.size) {
                    val kind = tokens[i + 1]
                    val rawVal = tokens[i + 2].toIntOrNull()
                    if (rawVal != null) {
                        eval = when (kind) {
                            "mate" -> EvalScore(EvalType.MATE, rawVal.coerceIn(-MAX_MATE_SCORE, MAX_MATE_SCORE) * turnSign)
                            "cp" -> EvalScore(EvalType.CP, rawVal.coerceIn(-MAX_CP_SCORE, MAX_CP_SCORE) * turnSign)
                            else -> null
                        }
                    }
                    i += 2
                }
                "pv" -> {
                    pvStart = i + 1
                    break
                }
            }
            i++
        }
        if (pvStart < 0 || pvStart >= tokens.size) return null
        val pvMoves = ArrayList<String>(min(MAX_PV_MOVES, tokens.size - pvStart))
        for (idx in pvStart until tokens.size) {
            val tok = tokens[idx]
            if (tok.isEmpty()) continue
            if (!isValidUciMoveToken(tok)) break
            pvMoves.add(tok)
            if (pvMoves.size >= MAX_PV_MOVES) break
        }
        if (pvMoves.isEmpty()) return null
        val moveObj = pos.parseUciMove(pvMoves[0]) ?: return null
        pvMoves[0] = moveObj.uci()
        return EngineLine(
            rank = multipv,
            move = moveObj.uci(),
            san = pos.toSan(moveObj),
            evaluation = eval,
            depth = depth,
            pv = pvMoves
        )
    }

    private fun isValidUciMoveToken(token: String): Boolean {
        val len = token.length
        if (len != 4 && len != 5) return false
        if (token[0] !in 'a'..'h' || token[1] !in '1'..'8' ||
            token[2] !in 'a'..'h' || token[3] !in '1'..'8'
        ) {
            return false
        }
        if (len == 5) {
            val promo = token[4]
            if (promo != 'q' && promo != 'r' && promo != 'b' && promo != 'n') return false
        }
        return true
    }

    private fun sendCommand(cmd: String) {
        if (cmd.isEmpty() || cmd.length > MAX_UCI_CMD_LEN || !cmd.all { it.code in 0x20..0x7E }) {
            return
        }
        synchronized(writeLock) {
            try {
                val w = writer ?: return
                w.write(cmd)
                w.write('\n'.code)
                w.flush()
            } catch (_: Exception) {
            }
        }
    }

    fun destroyProcess() {
        val proc: Process?
        val r: BufferedReader?
        val w: BufferedWriter?
        synchronized(processLock) {
            proc = process
            r = reader
            w = writer
            process = null
            reader = null
            writer = null
            pendingNativeBestMoves = 0
        }
        synchronized(writeLock) {
            try {
                w?.write("quit\n")
                w?.flush()
            } catch (_: Exception) {
            }
            try {
                w?.close()
            } catch (_: Exception) {
            }
        }
        try {
            proc?.inputStream?.close()
        } catch (_: Exception) {
        }
        try {
            r?.close()
        } catch (_: Exception) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                proc?.destroyForcibly()
            } else {
                proc?.destroy()
            }
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        EngineUpdateManager.removeReloadListener(engineReloadListener)
        stopCurrentSearch()
        destroyProcess()
        if (wasmEngineInitialized) {
            wasmEngine.destroy()
        }
        executor.shutdownNow()
        watchdog.shutdownNow()
    }

    companion object {
        private const val MAX_CACHE_ENTRIES = 64
        private const val MAX_UCI_CMD_LEN = 256
        private const val MAX_UCI_LINE_LEN = 4096
        private const val MAX_DEPTH = 256
        private const val MAX_MULTIPV = 10
        private const val MAX_PERSONA_CANDIDATES = 8
        private const val MAX_PERSONA_SUGGESTIONS = 4
        private const val MAX_PV_MOVES = 12
        private const val MAX_CP_SCORE = 50_000
        private const val MAX_MATE_SCORE = 256
    }
}
