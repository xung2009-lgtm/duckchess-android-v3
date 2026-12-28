package com.duckchess.live.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.duckchess.live.model.EngineInfoRepository
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * DroidFish-style native Stockfish manager adapted for targetSdk 34+:
 * - Executes small (-DNNUE_EMBEDDING_OFF) PIE binaries from nativeLibraryDir
 *   with automatic SIMD (DOTPROD/NEON/SSE4.1) -> _nosimd fallback.
 * - Keeps the shared NNUE network file outside the executable in filesDir/engine/,
 *   extracted once from assets/nnue/ or updated via EngineUpdateManager.
 */
object NativeEngineManager {
    data class BinaryCandidate(
        val file: File,
        val abi: String,
        val simdTag: String,
        val isSimd: Boolean
    )

    data class NativeBuildMeta(
        val engineName: String,
        val commit: String,
        val nnueFile: String,
        val nnuePrefixSha256: String,
        val nnueFullSha256: String,
        val nnueSizeBytes: Long,
        val nnueEmbedded: Boolean
    )

    data class NnueResolution(
        val file: File,
        val fileName: String,
        val sizeBytes: Long,
        val isDownloadedUpdate: Boolean
    )

    const val PRIMARY_LIB_NAME = "libstockfish.so"
    const val NOSIMD_LIB_NAME = "libstockfish_nosimd.so"
    const val NATIVE_META_ASSET = "engine/native-meta.json"
    const val NNUE_ASSET_DIR = "nnue"
    const val NNUE_META_FILE = "engine-nnue-meta.json"

    private const val MIN_VALID_NNUE_BYTES = 1024L * 1024L
    private const val MIN_FREE_SPACE_BUFFER_BYTES = 24L * 1024L * 1024L
    private val NNUE_NAME_REGEX = Regex("^nn-[0-9a-f]{12}\\.nnue$", RegexOption.IGNORE_CASE)
    private val EVAL_FILE_MACRO_REGEX = Regex("#define\\s+EvalFileDefaultName\\s+\"(nn-[0-9a-f]{12}\\.nnue)\"")

    private val extractLock = Any()
    private val prewarmInProgress = AtomicBoolean(false)

    fun hasNativeBinary(context: Context): Boolean = detectCandidates(context).isNotEmpty()

    fun detectCandidates(context: Context): List<BinaryCandidate> {
        val libDirPath = context.applicationInfo?.nativeLibraryDir ?: return emptyList()
        val libDir = File(libDirPath)
        val features = readProcCpuFeatures()
        @Suppress("DEPRECATION")
        val abis = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Build.SUPPORTED_ABIS ?: emptyArray()
        } else {
            arrayOf(Build.CPU_ABI)
        }
        return selectCandidatesFor(abis, features, libDir)
    }

    internal fun selectCandidatesFor(
        supportedAbis: Array<String>,
        cpuFeatures: Set<String>,
        nativeLibDir: File?
    ): List<BinaryCandidate> {
        if (nativeLibDir == null || !nativeLibDir.isDirectory) return emptyList()
        val simdFile = File(nativeLibDir, PRIMARY_LIB_NAME)
        val nosimdFile = File(nativeLibDir, NOSIMD_LIB_NAME)
        val out = ArrayList<BinaryCandidate>(2)
        val seenPaths = HashSet<String>(4)

        fun addIfExists(file: File, abi: String, tag: String, isSimd: Boolean) {
            if (!file.isFile) return
            val key = file.absolutePath
            if (seenPaths.add(key)) {
                out.add(BinaryCandidate(file, abi, tag, isSimd))
            }
        }

        val normalizedAbis = supportedAbis.map { it.trim().lowercase(Locale.US) }
        for (abi in normalizedAbis) {
            when (abi) {
                "arm64-v8a" -> {
                    val hasDotprod = "asimddp" in cpuFeatures
                    if (hasDotprod) {
                        addIfExists(simdFile, abi, "DOTPROD", true)
                        addIfExists(nosimdFile, abi, "NEON", false)
                    } else {
                        addIfExists(nosimdFile, abi, "NEON", false)
                        addIfExists(simdFile, abi, "DOTPROD", true)
                    }
                    if (out.isNotEmpty()) return out
                }
                "armeabi-v7a" -> {
                    val hasNeon = "neon" in cpuFeatures || "asimd" in cpuFeatures
                    if (hasNeon) {
                        addIfExists(simdFile, abi, "NEON", true)
                        addIfExists(nosimdFile, abi, "ARMv7", false)
                    } else {
                        addIfExists(nosimdFile, abi, "ARMv7", false)
                        addIfExists(simdFile, abi, "NEON", true)
                    }
                    if (out.isNotEmpty()) return out
                }
                "x86_64" -> {
                    val hasSse41 = ("sse4_1" in cpuFeatures || "sse4.1" in cpuFeatures) &&
                        "popcnt" in cpuFeatures
                    if (hasSse41) {
                        addIfExists(simdFile, abi, "SSE4.1", true)
                        addIfExists(nosimdFile, abi, "x86_64", false)
                    } else {
                        addIfExists(nosimdFile, abi, "x86_64", false)
                        addIfExists(simdFile, abi, "SSE4.1", true)
                    }
                    if (out.isNotEmpty()) return out
                }
            }
        }

        val fallbackAbi = normalizedAbis.firstOrNull().orEmpty().ifEmpty { "native" }
        addIfExists(simdFile, fallbackAbi, "SIMD", true)
        addIfExists(nosimdFile, fallbackAbi, "NOSIMD", false)
        return out
    }

    internal fun parseCpuFeatures(cpuInfoText: String): Set<String> {
        val out = HashSet<String>(32)
        for (line in cpuInfoText.lineSequence()) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim().lowercase(Locale.US)
            if (key == "features" || key == "flags") {
                val vals = line.substring(idx + 1).trim().split(Regex("\\s+"))
                for (tok in vals) {
                    if (tok.isNotEmpty()) out.add(tok.lowercase(Locale.US))
                }
            }
        }
        return out
    }

    private fun readProcCpuFeatures(): Set<String> {
        return try {
            val text = File("/proc/cpuinfo").readText(StandardCharsets.UTF_8)
            parseCpuFeatures(text)
        } catch (_: Throwable) {
            emptySet()
        }
    }

    fun readNativeMeta(context: Context): NativeBuildMeta? {
        return try {
            val raw = context.assets.open(NATIVE_META_ASSET).use {
                it.readBytes().toString(StandardCharsets.UTF_8)
            }
            parseNativeMeta(raw)
        } catch (_: Throwable) {
            null
        }
    }

    internal fun parseNativeMeta(rawJson: String): NativeBuildMeta? {
        return try {
            val obj = JSONObject(rawJson)
            val nnueFile = obj.optString("nnueFile", "").trim()
            if (nnueFile.isNotEmpty() && !isValidNnueFileName(nnueFile)) return null
            NativeBuildMeta(
                engineName = obj.optString("engineName", "Stockfish").trim().ifEmpty { "Stockfish" },
                commit = obj.optString("commit", "").trim(),
                nnueFile = nnueFile.lowercase(Locale.US),
                nnuePrefixSha256 = obj.optString("nnuePrefixSha256", "").trim().lowercase(Locale.US),
                nnueFullSha256 = obj.optString("nnueFullSha256", "").trim().lowercase(Locale.US),
                nnueSizeBytes = obj.optLong("nnueSizeBytes", 0L).coerceAtLeast(0L),
                nnueEmbedded = obj.optBoolean("nnueEmbedded", false)
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun isValidNnueFileName(name: String): Boolean =
        NNUE_NAME_REGEX.matches(name.trim())

    fun expectedPrefixFromName(name: String): String? {
        val clean = name.trim().lowercase(Locale.US)
        if (!isValidNnueFileName(clean)) return null
        return clean.removePrefix("nn-").removeSuffix(".nnue")
    }

    fun extractEvalFileFromHeader(headerText: String): String? {
        val match = EVAL_FILE_MACRO_REGEX.find(headerText)?.groupValues?.getOrNull(1) ?: return null
        val lower = match.lowercase(Locale.US)
        return lower.takeIf { isValidNnueFileName(it) }
    }

    fun hasBundledNnueAsset(context: Context): Boolean {
        val meta = readNativeMeta(context) ?: return false
        if (meta.nnueFile.isEmpty()) return false
        return try {
            context.assets.list(NNUE_ASSET_DIR)?.contains(meta.nnueFile) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun activeNnueInfo(context: Context): NnueResolution? {
        val dir = EngineUpdateManager.engineDir(context)
        readDownloadedNnueMeta(dir)?.let { dl ->
            val file = File(dir, dl.fileName)
            if (isVerifiedMarkerValid(file, dl.sha256, dl.sizeBytes)) {
                return NnueResolution(file, dl.fileName, file.length(), isDownloadedUpdate = true)
            }
        }
        val meta = readNativeMeta(context) ?: return null
        if (meta.nnueFile.isEmpty()) return null
        val bundledTarget = File(dir, meta.nnueFile)
        val expectedHash = meta.nnueFullSha256.ifEmpty { meta.nnuePrefixSha256 }
        if (isVerifiedMarkerValid(bundledTarget, expectedHash, meta.nnueSizeBytes)) {
            return NnueResolution(
                file = bundledTarget,
                fileName = meta.nnueFile,
                sizeBytes = bundledTarget.length(),
                isDownloadedUpdate = false
            )
        }
        return null
    }

    fun prewarmAsync(context: Context) {
        val appContext = context.applicationContext
        if (!hasNativeBinary(appContext)) return
        if (activeNnueInfo(appContext) != null) return
        if (!hasBundledNnueAsset(appContext)) return
        if (!prewarmInProgress.compareAndSet(false, true)) return
        Thread({
            try {
                ensureNnueReady(appContext)
            } catch (_: Throwable) {
            } finally {
                prewarmInProgress.set(false)
            }
        }, "duckchess-nnue-prewarm").apply { isDaemon = true }.start()
    }

    fun ensureNnueReady(
        context: Context,
        onProgress: ((Int) -> Unit)? = null
    ): NnueResolution? {
        val appContext = context.applicationContext
        activeNnueInfo(appContext)?.let { return it }

        synchronized(extractLock) {
            activeNnueInfo(appContext)?.let { return it }
            val meta = readNativeMeta(appContext) ?: return null
            if (meta.nnueFile.isEmpty() || !hasBundledNnueAsset(appContext)) {
                return null
            }
            val dir = EngineUpdateManager.engineDir(appContext)
            if (!dir.exists() && !dir.mkdirs()) return null

            val target = File(dir, meta.nnueFile)
            val expectedHash = meta.nnueFullSha256.ifEmpty { meta.nnuePrefixSha256 }

            // If file already sits on disk without marker (e.g. previous marker cleanup), verify it directly.
            if (target.isFile && target.length() >= MIN_VALID_NNUE_BYTES) {
                val digest = computeAndVerifySha256(target, meta.nnueFullSha256, meta.nnuePrefixSha256)
                if (digest != null) {
                    writeVerifiedMarker(target, digest)
                    return NnueResolution(target, meta.nnueFile, target.length(), isDownloadedUpdate = false)
                }
                target.delete()
            }

            val required = (meta.nnueSizeBytes.takeIf { it > 0L } ?: (140L * 1024L * 1024L)) +
                MIN_FREE_SPACE_BUFFER_BYTES
            val usable = dir.usableSpace
            if (usable > 0L && required > usable) {
                return null
            }

            val tmp = File(dir, "${meta.nnueFile}.tmp")
            tmp.delete()
            return try {
                val md = MessageDigest.getInstance("SHA-256")
                var total = 0L
                var lastPct = -1
                val expectedTotal = meta.nnueSizeBytes

                appContext.assets.open("$NNUE_ASSET_DIR/${meta.nnueFile}").use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            md.update(buf, 0, n)
                            out.write(buf, 0, n)
                            if (expectedTotal > 0L) {
                                val pct = ((total * 100L) / expectedTotal).toInt().coerceIn(0, 100)
                                if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                                    lastPct = pct
                                    onProgress?.invoke(pct)
                                    EngineInfoRepository.update(
                                        label = "Đang giải nén NNUE ($pct%)…",
                                        rawName = meta.engineName,
                                        isNative = true,
                                        nnueName = meta.nnueFile
                                    )
                                }
                            }
                        }
                    }
                }

                if (total < MIN_VALID_NNUE_BYTES) {
                    tmp.delete()
                    return null
                }
                val actualSha = md.digest().joinToString("") { "%02x".format(it) }
                val expectedPrefix = meta.nnuePrefixSha256.ifEmpty { expectedPrefixFromName(meta.nnueFile).orEmpty() }
                if (expectedPrefix.isNotEmpty() && !actualSha.startsWith(expectedPrefix, ignoreCase = true)) {
                    tmp.delete()
                    return null
                }
                if (meta.nnueFullSha256.isNotEmpty() && !actualSha.equals(meta.nnueFullSha256, ignoreCase = true)) {
                    tmp.delete()
                    return null
                }

                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    return null
                }
                writeVerifiedMarker(target, actualSha)
                cleanupStaleNnueFiles(dir, keepName = meta.nnueFile)
                NnueResolution(target, meta.nnueFile, target.length(), isDownloadedUpdate = false)
            } catch (_: Throwable) {
                tmp.delete()
                null
            }
        }
    }

    /**
     * Proves that a native binary can load and evaluate 1 node with [nnueFile] before
     * activating an updated external network.
     */
    fun probeNnueWithBinary(binary: File, nnueFile: File): Boolean {
        if (!binary.isFile || !nnueFile.isFile || nnueFile.length() < MIN_VALID_NNUE_BYTES) {
            return false
        }
        if (!binary.canExecute()) {
            binary.setExecutable(true)
        }
        var proc: Process? = null
        val finished = AtomicBoolean(false)
        var watchdogThread: Thread? = null
        return try {
            val pb = ProcessBuilder(binary.absolutePath)
            pb.directory(nnueFile.parentFile)
            pb.redirectErrorStream(true)
            proc = pb.start()
            val startedProc = proc
            val deadline = System.currentTimeMillis() + 12_000L
            watchdogThread = Thread({
                while (!finished.get()) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) {
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                startedProc.destroyForcibly()
                            } else {
                                startedProc.destroy()
                            }
                        } catch (_: Throwable) {
                        }
                        break
                    }
                    try {
                        Thread.sleep(minOf(remaining, 100L))
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }, "duckchess-nnue-probe-wd").apply {
                isDaemon = true
                start()
            }

            val reader = BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8))

            fun send(cmd: String) {
                writer.write(cmd)
                writer.write('\n'.code)
                writer.flush()
            }

            send("uci")
            var gotUciOk = false
            while (System.currentTimeMillis() < deadline) {
                val line = readProbeLine(reader, deadline) ?: break
                if (line.trim() == "uciok") {
                    gotUciOk = true
                    break
                }
            }
            if (!gotUciOk) return false

            send("setoption name Threads value 1")
            send("setoption name Hash value 16")
            send("setoption name EvalFile value ${nnueFile.absolutePath}")
            send("isready")

            var gotReadyOk = false
            while (System.currentTimeMillis() < deadline) {
                val line = readProbeLine(reader, deadline) ?: break
                if (containsNnueError(line)) return false
                if (line.trim() == "readyok") {
                    gotReadyOk = true
                    break
                }
            }
            if (!gotReadyOk) return false

            send("position startpos")
            send("go nodes 1")
            var gotBestMove = false
            while (System.currentTimeMillis() < deadline) {
                val line = readProbeLine(reader, deadline) ?: break
                if (containsNnueError(line)) return false
                if (line.startsWith("bestmove ")) {
                    gotBestMove = true
                    break
                }
            }
            try {
                send("quit")
            } catch (_: Throwable) {
            }
            gotBestMove
        } catch (_: Throwable) {
            false
        } finally {
            finished.set(true)
            watchdogThread?.interrupt()
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    proc?.waitFor(200, TimeUnit.MILLISECONDS)
                    proc?.destroyForcibly()
                } else {
                    proc?.destroy()
                }
            } catch (_: Throwable) {
            }
        }
    }

    internal fun containsNnueError(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        return lower.contains("error:") ||
            lower.contains("wrong nnue") ||
            lower.contains("failed to load") ||
            lower.contains("was not loaded successfully")
    }

    private fun readProbeLine(reader: BufferedReader, deadlineMs: Long): String? {
        if (System.currentTimeMillis() >= deadlineMs) return null
        return reader.readLine()
    }

    fun recommendedHashMb(context: Context): Int {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return 48
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val totalGb = memInfo.totalMem / (1024L * 1024L * 1024L)
            when {
                totalGb >= 5L -> 64
                totalGb >= 3L -> 48
                else -> 24
            }
        } catch (_: Throwable) {
            48
        }
    }

    fun computeAndVerifySha256(
        file: File,
        expectedFullSha256: String?,
        expectedPrefixSha256: String?
    ): String? {
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            val prefix = expectedPrefixSha256?.trim()?.lowercase(Locale.US).orEmpty()
            val full = expectedFullSha256?.trim()?.lowercase(Locale.US).orEmpty()
            if (prefix.isNotEmpty() && !actual.startsWith(prefix)) return null
            if (full.isNotEmpty() && actual != full) return null
            actual
        } catch (_: Throwable) {
            null
        }
    }

    fun writeVerifiedMarker(nnueFile: File, sha256: String) {
        try {
            val marker = File(nnueFile.parentFile, "${nnueFile.name}.verified")
            FileOutputStream(marker).use {
                it.write(sha256.lowercase(Locale.US).toByteArray(StandardCharsets.UTF_8))
            }
        } catch (_: Throwable) {
        }
    }

    private fun isVerifiedMarkerValid(file: File, expectedHash: String, expectedSize: Long): Boolean {
        if (!file.isFile || file.length() < MIN_VALID_NNUE_BYTES) return false
        if (expectedSize > 0L && file.length() != expectedSize) return false
        val marker = File(file.parentFile, "${file.name}.verified")
        if (!marker.isFile) return false
        val stored = try {
            marker.readText(StandardCharsets.UTF_8).trim().lowercase(Locale.US)
        } catch (_: Throwable) {
            return false
        }
        if (stored.length != 64) return false
        val expected = expectedHash.trim().lowercase(Locale.US)
        return when {
            expected.length == 64 -> stored == expected
            expected.isNotEmpty() -> stored.startsWith(expected)
            else -> {
                val fromName = expectedPrefixFromName(file.name)
                fromName == null || stored.startsWith(fromName)
            }
        }
    }

    data class DownloadedNnueMeta(
        val fileName: String,
        val sha256: String,
        val sizeBytes: Long
    )

    fun readDownloadedNnueMeta(dir: File): DownloadedNnueMeta? {
        return try {
            val f = File(dir, NNUE_META_FILE)
            if (!f.isFile || f.length() > 16 * 1024L) return null
            val obj = JSONObject(f.readText(StandardCharsets.UTF_8))
            val name = obj.optString("fileName", "").trim().lowercase(Locale.US)
            val sha = obj.optString("sha256", "").trim().lowercase(Locale.US)
            val size = obj.optLong("sizeBytes", 0L)
            if (!isValidNnueFileName(name) || sha.length != 64 || size < MIN_VALID_NNUE_BYTES) {
                return null
            }
            DownloadedNnueMeta(name, sha, size)
        } catch (_: Throwable) {
            null
        }
    }

    fun cleanupStaleNnueFiles(dir: File, keepName: String) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            val name = f.name
            val isNnueArtifact = (name.startsWith("nn-") &&
                (name.endsWith(".nnue") || name.endsWith(".nnue.verified") ||
                    name.endsWith(".nnue.tmp") || name.endsWith(".nnue.bak")))
            if (isNnueArtifact &&
                name != keepName &&
                name != "$keepName.verified"
            ) {
                f.delete()
            }
        }
    }

    fun discardDownloadedNnue(context: Context): Boolean {
        val dir = EngineUpdateManager.engineDir(context)
        val dl = readDownloadedNnueMeta(dir) ?: return false
        File(dir, dl.fileName).delete()
        File(dir, "${dl.fileName}.verified").delete()
        File(dir, "${dl.fileName}.part").delete()
        File(dir, "${dl.fileName}.bak").delete()
        File(dir, NNUE_META_FILE).delete()
        return true
    }
}
