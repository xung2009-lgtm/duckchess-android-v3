package com.duckchess.live.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.duckchess.live.model.EngineInfoRepository
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Runtime Stockfish updater supporting BOTH:
 * 1) DroidFish-style Native NNUE mode (preferred when libstockfish.so is installed):
 *    Fetches & verifies the latest compatible Stockfish NNUE network (nn-*.nnue) into
 *    context.filesDir/engine/, probes compatibility with the native binary before swapping,
 *    and falls back to the APK's matching EvalFileDefaultName on Lite Native builds.
 * 2) WebView WASM fallback mode (when no native binary is available for the device ABI):
 *    Fetches & verifies stockfish.js releases (Lite / Full) from nmrugg/stockfish.js.
 */
object EngineUpdateManager {
    data class EngineRelease(
        val tag: String,
        val version: String,
        val channel: String,
        val jsUrl: String,
        val jsSha256: String,
        val jsSizeBytes: Long,
        val wasmUrl: String,
        val wasmSha256: String,
        val wasmSizeBytes: Long,
        val asmUrl: String?,
        val asmSha256: String?,
        val asmSizeBytes: Long
    )

    data class UpdateResult(
        val success: Boolean,
        val message: String,
        val version: String = "",
        val updated: Boolean = false
    )

    const val BUNDLED_VERSION = "19.0.2"
    const val BUNDLED_CHANNEL = "lite"

    private const val WASM_API_URL = "https://api.github.com/repos/nmrugg/stockfish.js/releases/latest"
    private const val EVALUATE_H_URL = "https://raw.githubusercontent.com/official-stockfish/Stockfish/master/src/evaluate.h"
    private const val NNUE_PRIMARY_BASE = "https://tests.stockfishchess.org/api/nn/"
    private const val NNUE_MIRROR_BASE = "https://github.com/official-stockfish/networks/raw/master/"
    private const val META_FILE_NAME = "engine-meta.json"
    private const val MAX_JSON_BYTES = 512 * 1024
    private const val MAX_HEADER_BYTES = 128 * 1024
    private const val MAX_ASSET_BYTES = 260L * 1024 * 1024
    private const val MIN_FREE_SPACE_BUFFER_BYTES = 24L * 1024 * 1024
    private const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val PROGRESS_INTERVAL_MS = 250L

    private const val KEY_VERSION = "engine_installed_version"
    private const val KEY_CHANNEL = "engine_channel"
    private const val KEY_AUTO_UPDATE = "engine_auto_update"
    private const val KEY_LAST_CHECK_MS = "engine_last_check_ms"
    private const val KEY_INCOMPAT_NNUE = "engine_incompat_nnue"
    private const val KEY_INCOMPAT_COMMIT = "engine_incompat_commit"

    private val ALLOWED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "raw.githubusercontent.com",
        "media.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com",
        "tests.stockfishchess.org"
    )

    private val ENGINE_FILES = listOf("stockfish.js", "stockfish.wasm", "stockfish-asm.js")

    private val reloadListeners = CopyOnWriteArrayList<() -> Unit>()
    private val updateInProgress = AtomicBoolean(false)
    private val tlsSocketFactory: SSLSocketFactory by lazy { buildTls12Factory() }

    fun addReloadListener(listener: () -> Unit) {
        reloadListeners.addIfAbsent(listener)
    }

    fun removeReloadListener(listener: () -> Unit) {
        reloadListeners.remove(listener)
    }

    fun isUpdating(): Boolean = updateInProgress.get()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("duckchess_live_prefs", Context.MODE_PRIVATE)

    fun engineDir(context: Context): File =
        File(context.applicationContext.filesDir, "engine")

    fun hasDownloadedEngine(context: Context): Boolean {
        if (NativeEngineManager.hasNativeBinary(context)) {
            if (NativeEngineManager.readDownloadedNnueMeta(engineDir(context)) != null) {
                return true
            }
        }
        val dir = engineDir(context)
        val js = File(dir, "stockfish.js")
        val wasm = File(dir, "stockfish.wasm")
        return js.isFile && js.length() > 0L && wasm.isFile && wasm.length() > 0L
    }

    fun downloadedSizeBytes(context: Context): Long {
        val dir = engineDir(context)
        if (!dir.isDirectory) return 0L
        var total = 0L
        NativeEngineManager.readDownloadedNnueMeta(dir)?.let { dl ->
            val nnue = File(dir, dl.fileName)
            if (nnue.isFile) total += nnue.length()
        }
        for (name in ENGINE_FILES) {
            val f = File(dir, name)
            if (f.isFile) total += f.length()
        }
        return total
    }

    fun installedVersion(context: Context): String {
        if (NativeEngineManager.hasNativeBinary(context)) {
            val active = NativeEngineManager.activeNnueInfo(context)
            if (active != null) return active.fileName.removeSuffix(".nnue")
            if (NativeEngineManager.hasBundledNnueAsset(context)) {
                val meta = NativeEngineManager.readNativeMeta(context)
                if (meta != null && meta.nnueFile.isNotEmpty()) {
                    return meta.nnueFile.removeSuffix(".nnue")
                }
            }
        }
        if (!hasDownloadedWasm(context)) return BUNDLED_VERSION
        val metaVersion = readMeta(context)?.optString("version", "").orEmpty()
        if (metaVersion.isNotEmpty()) return metaVersion
        return prefs(context).getString(KEY_VERSION, BUNDLED_VERSION)
            ?.takeIf { it.isNotEmpty() } ?: BUNDLED_VERSION
    }

    private fun hasDownloadedWasm(context: Context): Boolean {
        val dir = engineDir(context)
        val js = File(dir, "stockfish.js")
        val wasm = File(dir, "stockfish.wasm")
        return js.isFile && js.length() > 0L && wasm.isFile && wasm.length() > 0L
    }

    fun currentChannel(context: Context): String {
        if (NativeEngineManager.hasNativeBinary(context)) return "native"
        if (!hasDownloadedWasm(context)) return BUNDLED_CHANNEL
        val metaChannel = readMeta(context)?.optString("channel", "").orEmpty()
        if (metaChannel == "full" || metaChannel == "lite") return metaChannel
        val raw = prefs(context).getString(KEY_CHANNEL, BUNDLED_CHANNEL) ?: BUNDLED_CHANNEL
        return if (raw == "full") "full" else "lite"
    }

    fun isAutoUpdateEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_UPDATE, true)

    fun setAutoUpdateEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()
    }

    fun displayName(context: Context): String {
        val candidates = NativeEngineManager.detectCandidates(context)
        if (candidates.isNotEmpty()) {
            val primary = candidates.first()
            val activeNnue = NativeEngineManager.activeNnueInfo(context)
            if (activeNnue != null || NativeEngineManager.hasBundledNnueAsset(context)) {
                val meta = NativeEngineManager.readNativeMeta(context)
                val netLabel = (activeNnue?.fileName ?: meta?.nnueFile.orEmpty()).removeSuffix(".nnue")
                return buildString {
                    append("Native SF · ").append(primary.simdTag)
                    if (netLabel.isNotEmpty()) append(" (").append(netLabel).append(')')
                }
            }
            return "SF19 Lite WASM (chờ tải NNUE)"
        }
        val version = installedVersion(context)
        val major = Regex("^\\d+").find(version)?.value ?: version
        val channel = currentChannel(context)
        val chLabel = if (channel == "full") "Full" else "Lite"
        return "SF$major $chLabel WASM ($version)"
    }

    fun sourceLabel(context: Context): String {
        if (NativeEngineManager.hasNativeBinary(context)) {
            val active = NativeEngineManager.activeNnueInfo(context)
            return when {
                active != null && active.isDownloadedUpdate ->
                    "Native NNUE · Đã tải (${formatBytes(active.sizeBytes)})"
                active != null ->
                    "Native NNUE · Tích hợp (${formatBytes(active.sizeBytes)})"
                NativeEngineManager.hasBundledNnueAsset(context) ->
                    "Native NNUE · Sẵn trong APK"
                else ->
                    "Chưa có tệp NNUE (tạm chạy WASM)"
            }
        }
        return if (hasDownloadedWasm(context)) {
            "Đã lưu (${formatBytes(downloadedSizeBytes(context))})"
        } else {
            "Tích hợp APK"
        }
    }

    fun detailedStatus(context: Context): String {
        val info = EngineInfoRepository.current
        val live = info.label
        val installed = displayName(context)
        val source = sourceLabel(context)
        val candidates = NativeEngineManager.detectCandidates(context)
        return buildString {
            append("Đang chạy: ").append(live)
            if (candidates.isNotEmpty()) {
                val c = candidates.first()
                append("\nKiến trúc native: ").append(c.abi).append(" · ").append(c.simdTag)
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                val hashMb = NativeEngineManager.recommendedHashMb(context)
                append(" · ").append(threads).append(" luồng / Hash ").append(hashMb).append(" MB")
            }
            append("\nCấu hình: ").append(installed).append(" · ").append(source)
            if (info.isFallback && info.fallbackReason.isNotBlank()) {
                append("\nLý do dự phòng: ").append(info.fallbackReason)
            }
        }
    }

    /** Called from UI thread-safe background code; auto-installs only on unmetered networks. */
    fun autoCheckIfDue(context: Context, onResult: ((UpdateResult) -> Unit)? = null) {
        val appContext = context.applicationContext
        val p = prefs(appContext)
        if (!isAutoUpdateEnabled(appContext)) return
        val hasNative = NativeEngineManager.hasNativeBinary(appContext)
        val missingLiteNnue = hasNative &&
            NativeEngineManager.activeNnueInfo(appContext) == null &&
            !NativeEngineManager.hasBundledNnueAsset(appContext)
        val now = System.currentTimeMillis()
        if (!missingLiteNnue && now - p.getLong(KEY_LAST_CHECK_MS, 0L) < CHECK_INTERVAL_MS) return
        if (!isUnmeteredConnected(appContext)) return
        if (!updateInProgress.compareAndSet(false, true)) return

        Thread({
            try {
                if (hasNative) {
                    val result = updateNativeNnueInternal(appContext, onProgress = null, skipKnownIncompatible = true)
                    p.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                    if (result.updated) onResult?.invoke(result)
                } else {
                    val current = installedVersion(appContext)
                    val channel = currentChannel(appContext)
                    val release = checkLatest(channel, current, allowSameVersion = false)
                    p.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                    if (release == null) return@Thread
                    val result = installInternal(appContext, release, null)
                    onResult?.invoke(result)
                }
            } catch (_: Throwable) {
                p.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
            } finally {
                updateInProgress.set(false)
            }
        }, "duckchess-engine-autoupdate").apply { isDaemon = true }.start()
    }

    /** Manual update flow (allows metered networks). */
    fun checkAndInstallManual(
        context: Context,
        channel: String = currentChannel(context),
        onProgress: ((String) -> Unit)? = null,
        onResult: ((UpdateResult) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        if (!updateInProgress.compareAndSet(false, true)) {
            onResult?.invoke(UpdateResult(false, "Đang có tác vụ tải Stockfish khác…"))
            return
        }
        Thread({
            try {
                val hasNative = NativeEngineManager.hasNativeBinary(appContext)
                if (hasNative && (channel == "native" || channel != "lite" && channel != "full")) {
                    val result = updateNativeNnueInternal(appContext, onProgress)
                    onResult?.invoke(result)
                    return@Thread
                }

                val normalizedChannel = if (channel == "full") "full" else "lite"
                val installed = installedVersion(appContext)
                val installedChannel = currentChannel(appContext)
                val alreadySaved = hasDownloadedWasm(appContext)
                onProgress?.invoke("Đang kiểm tra GitHub Releases…")
                val release = checkLatest(normalizedChannel, installed, allowSameVersion = true)
                val result = when {
                    release == null -> {
                        UpdateResult(false, "Không tìm thấy gói Stockfish phù hợp trên GitHub")
                    }
                    !isNewer(release.version, installed) &&
                        release.channel == installedChannel &&
                        (alreadySaved || (release.version == BUNDLED_VERSION && release.channel == BUNDLED_CHANNEL)) -> {
                        val chName = if (release.channel == "full") "Full" else "Lite"
                        prefs(appContext).edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                        UpdateResult(
                            success = true,
                            message = "Đã là bản Stockfish mới nhất (${release.version} · $chName)",
                            version = release.version,
                            updated = false
                        )
                    }
                    else -> {
                        installInternal(appContext, release, onProgress)
                    }
                }
                onResult?.invoke(result)
            } catch (e: IOException) {
                val detail = e.message?.take(80)?.takeIf { it.isNotBlank() } ?: "kiểm tra mạng"
                onResult?.invoke(UpdateResult(false, "Không cập nhật được: $detail"))
            } catch (_: Throwable) {
                onResult?.invoke(UpdateResult(false, "Không cập nhật được — kiểm tra mạng"))
            } finally {
                updateInProgress.set(false)
            }
        }, "duckchess-engine-manual-update").apply { isDaemon = true }.start()
    }

    private fun updateNativeNnueInternal(
        context: Context,
        onProgress: ((String) -> Unit)?,
        skipKnownIncompatible: Boolean = false
    ): UpdateResult {
        val candidates = NativeEngineManager.detectCandidates(context)
        if (candidates.isEmpty()) {
            return UpdateResult(false, "Không tìm thấy binary native Stockfish")
        }
        val probeBin = candidates.last().file
        val primaryBin = candidates.first().file
        val localMeta = NativeEngineManager.readNativeMeta(context)
        val activeNnue = NativeEngineManager.activeNnueInfo(context)
        val binaryStamp = "${localMeta?.commit.orEmpty()}:${localMeta?.nnueFile.orEmpty()}"

        onProgress?.invoke("Đang kiểm tra mạng NNUE Stockfish mới nhất…")
        val upstreamNet = fetchUpstreamEvalFileName()
        var desiredNet = upstreamNet ?: localMeta?.nnueFile?.takeIf { it.isNotEmpty() }
            ?: return UpdateResult(false, "Không xác định được tên mạng NNUE mới nhất")

        if (skipKnownIncompatible) {
            val p = prefs(context)
            val badNet = p.getString(KEY_INCOMPAT_NNUE, "").orEmpty()
            val badStamp = p.getString(KEY_INCOMPAT_COMMIT, "").orEmpty()
            if (badStamp == binaryStamp && badNet.equals(desiredNet, ignoreCase = true)) {
                val fallbackLocal = localMeta?.nnueFile?.takeIf { it.isNotEmpty() }
                if (activeNnue == null && fallbackLocal != null && !fallbackLocal.equals(desiredNet, ignoreCase = true)) {
                    desiredNet = fallbackLocal
                } else {
                    return UpdateResult(
                        success = true,
                        message = "Giữ nguyên mạng NNUE tương thích hiện tại",
                        version = activeNnue?.fileName.orEmpty(),
                        updated = false
                    )
                }
            }
        }

        if (activeNnue != null && activeNnue.fileName.equals(desiredNet, ignoreCase = true)) {
            prefs(context).edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
            return UpdateResult(
                success = true,
                message = "Đã là mạng NNUE mới nhất ($desiredNet)",
                version = desiredNet,
                updated = false
            )
        }

        // Try downloading desiredNet first; if upstream changed NNUE architecture beyond this APK binary,
        // fall back cleanly to the APK's matching native-meta.json network when no NNUE is installed yet.
        val attempt = downloadAndActivateNnue(
            context = context,
            netName = desiredNet,
            expectedFullSha256 = if (desiredNet == localMeta?.nnueFile) localMeta.nnueFullSha256 else "",
            expectedSizeHint = if (desiredNet == localMeta?.nnueFile) localMeta.nnueSizeBytes else 138L * 1024 * 1024,
            primaryBin = primaryBin,
            fallbackBin = probeBin,
            binaryStamp = binaryStamp,
            onProgress = onProgress
        )
        if (attempt.updated || attempt.success) {
            return attempt
        }

        val bundledFallbackNet = localMeta?.nnueFile?.takeIf {
            it.isNotEmpty() && !it.equals(desiredNet, ignoreCase = true)
        }
        if (activeNnue == null && bundledFallbackNet != null) {
            onProgress?.invoke("Mạng $desiredNet cần APK mới hơn; đang tải mạng tương thích $bundledFallbackNet…")
            return downloadAndActivateNnue(
                context = context,
                netName = bundledFallbackNet,
                expectedFullSha256 = localMeta.nnueFullSha256,
                expectedSizeHint = localMeta.nnueSizeBytes,
                primaryBin = primaryBin,
                fallbackBin = probeBin,
                binaryStamp = binaryStamp,
                onProgress = onProgress
            )
        }
        return attempt
    }

    private fun downloadAndActivateNnue(
        context: Context,
        netName: String,
        expectedFullSha256: String,
        expectedSizeHint: Long,
        primaryBin: File,
        fallbackBin: File,
        binaryStamp: String,
        onProgress: ((String) -> Unit)?
    ): UpdateResult {
        if (!NativeEngineManager.isValidNnueFileName(netName)) {
            return UpdateResult(false, "Tên mạng NNUE không hợp lệ: $netName")
        }
        val prefixSha = NativeEngineManager.expectedPrefixFromName(netName) ?: return UpdateResult(false, "Tên mạng NNUE không hợp lệ")
        val dir = engineDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            return UpdateResult(false, "Không tạo được thư mục lưu NNUE")
        }
        val usable = dir.usableSpace
        val needBytes = (expectedSizeHint.takeIf { it > 0L } ?: (140L * 1024 * 1024)) + MIN_FREE_SPACE_BUFFER_BYTES
        if (usable > 0L && needBytes > usable) {
            return UpdateResult(false, "Thiếu bộ nhớ trống (cần ${formatBytes(needBytes)}, còn ${formatBytes(usable)})")
        }

        val part = File(dir, "$netName.part")
        part.delete()
        var actualSha: String? = null
        val urls = listOf("$NNUE_PRIMARY_BASE$netName", "$NNUE_MIRROR_BASE$netName")
        for (url in urls) {
            part.delete()
            onProgress?.invoke("Đang tải $netName…")
            actualSha = downloadVerifiedPrefix(
                urlStr = url,
                expectedPrefixSha256 = prefixSha,
                expectedFullSha256 = expectedFullSha256,
                expectedSizeHint = expectedSizeHint,
                target = part
            ) { read, total ->
                val msg = if (total > 0L) {
                    val pct = ((read * 100L) / total).coerceIn(0L, 100L)
                    "Đang tải $netName: $pct% (${formatBytes(read)} / ${formatBytes(total)})"
                } else {
                    "Đang tải $netName: ${formatBytes(read)}"
                }
                onProgress?.invoke(msg)
            }
            if (actualSha != null) break
        }

        if (actualSha == null || !part.isFile) {
            part.delete()
            return UpdateResult(false, "Tải hoặc kiểm tra SHA-256 thất bại: $netName")
        }

        onProgress?.invoke("Đang kiểm tra tương thích với Stockfish native…")
        val compatible = NativeEngineManager.probeNnueWithBinary(primaryBin, part) ||
            (fallbackBin != primaryBin && NativeEngineManager.probeNnueWithBinary(fallbackBin, part))
        if (!compatible) {
            part.delete()
            prefs(context).edit()
                .putString(KEY_INCOMPAT_NNUE, netName)
                .putString(KEY_INCOMPAT_COMMIT, binaryStamp)
                .apply()
            return UpdateResult(false, "Mạng $netName không tương thích với bản Stockfish trong APK; hãy cập nhật APK mới hơn")
        }
        prefs(context).edit()
            .remove(KEY_INCOMPAT_NNUE)
            .remove(KEY_INCOMPAT_COMMIT)
            .apply()

        val target = File(dir, netName)
        val bak = File(dir, "$netName.bak")
        bak.delete()
        if (target.exists() && !target.renameTo(bak)) {
            part.delete()
            return UpdateResult(false, "Không thể sao lưu mạng NNUE cũ")
        }
        if (!part.renameTo(target)) {
            if (bak.exists()) bak.renameTo(target)
            part.delete()
            return UpdateResult(false, "Không thể lưu mạng $netName")
        }
        bak.delete()

        NativeEngineManager.writeVerifiedMarker(target, actualSha)
        val metaFile = File(dir, NativeEngineManager.NNUE_META_FILE)
        val metaJson = JSONObject().apply {
            put("fileName", netName)
            put("sha256", actualSha)
            put("sizeBytes", target.length())
            put("updatedAtMs", System.currentTimeMillis())
        }
        FileOutputStream(metaFile).use { it.write(metaJson.toString().toByteArray(Charsets.UTF_8)) }
        NativeEngineManager.cleanupStaleNnueFiles(dir, keepName = netName)

        prefs(context).edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
        val label = displayName(context)
        EngineInfoRepository.update(label, "Native Stockfish ($netName)", isNative = true, nnueName = netName)
        notifyReloadListeners()
        return UpdateResult(
            success = true,
            message = "Đã nạp thành công $netName (${formatBytes(target.length())})",
            version = netName,
            updated = true
        )
    }

    private fun fetchUpstreamEvalFileName(): String? {
        return try {
            val conn = openHttpsWithRedirects(EVALUATE_H_URL)
            try {
                if (conn.responseCode != 200) return null
                val text = readBounded(conn.inputStream, MAX_HEADER_BYTES) ?: return null
                NativeEngineManager.extractEvalFileFromHeader(text)
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Manual check for WASM fallback (nmrugg/stockfish.js); returns null when already up to date. */
    fun checkLatest(
        channel: String,
        currentVersion: String,
        allowSameVersion: Boolean = false
    ): EngineRelease? {
        val conn = openHttpsWithRedirects(WASM_API_URL)
        try {
            val code = conn.responseCode
            if (code != 200) {
                throw IOException(
                    if (code == 403) "GitHub giới hạn lượt truy cập (HTTP 403)" else "HTTP $code"
                )
            }
            val body = readBounded(conn.inputStream, MAX_JSON_BYTES)
                ?: throw IOException("Dữ liệu phản hồi quá lớn")
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "")
            val remoteVersion = extractVersion(tag)
            if (remoteVersion.isEmpty()) return null
            if (!isNewer(remoteVersion, currentVersion) && !allowSameVersion) return null

            val assets = json.optJSONArray("assets") ?: return null
            var jsUrl = ""
            var jsSha = ""
            var jsSize = 0L
            var wasmUrl = ""
            var wasmSha = ""
            var wasmSize = 0L
            var asmUrl: String? = null
            var asmSha: String? = null
            var asmSize = 0L

            val jsPattern = if (channel == "lite") {
                Regex("^stockfish-\\d+(?:\\.\\d+)*-lite-single\\.js$", RegexOption.IGNORE_CASE)
            } else {
                Regex("^stockfish-\\d+(?:\\.\\d+)*-single\\.js$", RegexOption.IGNORE_CASE)
            }
            val wasmPattern = if (channel == "lite") {
                Regex("^stockfish-\\d+(?:\\.\\d+)*-lite-single\\.wasm$", RegexOption.IGNORE_CASE)
            } else {
                Regex("^stockfish-\\d+(?:\\.\\d+)*-single\\.wasm$", RegexOption.IGNORE_CASE)
            }
            val asmPattern = Regex("^stockfish-\\d+(?:\\.\\d+)*-asm\\.js$", RegexOption.IGNORE_CASE)

            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                val url = validateAssetUrl(asset.optString("browser_download_url", "")) ?: continue
                val digest = extractSha256(asset.optString("digest", ""))
                val size = asset.optLong("size", 0L).coerceAtLeast(0L)
                when {
                    jsPattern.matches(name) && jsUrl.isEmpty() && digest != null -> {
                        jsUrl = url; jsSha = digest; jsSize = size
                    }
                    wasmPattern.matches(name) && wasmUrl.isEmpty() && digest != null -> {
                        wasmUrl = url; wasmSha = digest; wasmSize = size
                    }
                    asmPattern.matches(name) && asmUrl == null && digest != null -> {
                        asmUrl = url; asmSha = digest; asmSize = size
                    }
                }
            }
            if (jsUrl.isEmpty() || wasmUrl.isEmpty()) return null
            return EngineRelease(
                tag = tag,
                version = remoteVersion,
                channel = channel,
                jsUrl = jsUrl,
                jsSha256 = jsSha,
                jsSizeBytes = jsSize,
                wasmUrl = wasmUrl,
                wasmSha256 = wasmSha,
                wasmSizeBytes = wasmSize,
                asmUrl = asmUrl,
                asmSha256 = asmSha,
                asmSizeBytes = asmSize
            )
        } finally {
            conn.disconnect()
        }
    }

    fun install(
        context: Context,
        release: EngineRelease,
        onProgress: ((String) -> Unit)? = null
    ): UpdateResult {
        if (!updateInProgress.compareAndSet(false, true)) {
            return UpdateResult(false, "Đang có tác vụ tải Stockfish khác…")
        }
        return try {
            installInternal(context.applicationContext, release, onProgress)
        } finally {
            updateInProgress.set(false)
        }
    }

    private fun installInternal(
        context: Context,
        release: EngineRelease,
        onProgress: ((String) -> Unit)?
    ): UpdateResult {
        val dir = engineDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            return UpdateResult(false, "Không tạo được thư mục lưu engine")
        }

        val requiredBytes = release.jsSizeBytes + release.wasmSizeBytes + release.asmSizeBytes +
            MIN_FREE_SPACE_BUFFER_BYTES
        val usableBytes = dir.usableSpace
        if (usableBytes > 0L && requiredBytes > usableBytes) {
            return UpdateResult(
                false,
                "Thiếu bộ nhớ trống (cần ${formatBytes(requiredBytes)}, còn ${formatBytes(usableBytes)})"
            )
        }

        data class DownloadSpec(val targetName: String, val url: String, val sha256: String, val expectedSize: Long, val optional: Boolean)
        val downloads = ArrayList<DownloadSpec>(3).apply {
            add(DownloadSpec("stockfish.js", release.jsUrl, release.jsSha256, release.jsSizeBytes, false))
            add(DownloadSpec("stockfish.wasm", release.wasmUrl, release.wasmSha256, release.wasmSizeBytes, false))
            if (release.asmUrl != null && release.asmSha256 != null) {
                add(DownloadSpec("stockfish-asm.js", release.asmUrl, release.asmSha256, release.asmSizeBytes, true))
            }
        }

        val staged = ArrayList<Pair<File, File>>()
        val backups = ArrayList<Pair<File, File>>()
        try {
            for (spec in downloads) {
                val part = File(dir, "${spec.targetName}.part")
                part.delete()
                onProgress?.invoke("Đang tải ${spec.targetName}…")
                val ok = downloadVerified(spec.url, spec.sha256, spec.expectedSize, part) { read, total ->
                    val label = if (total > 0L) {
                        val pct = ((read * 100L) / total).coerceIn(0L, 100L)
                        "Đang tải ${spec.targetName}: $pct% (${formatBytes(read)} / ${formatBytes(total)})"
                    } else {
                        "Đang tải ${spec.targetName}: ${formatBytes(read)}"
                    }
                    onProgress?.invoke(label)
                }
                if (!ok) {
                    part.delete()
                    if (spec.optional) continue
                    return UpdateResult(false, "Tải hoặc kiểm tra SHA-256 thất bại: ${spec.targetName}")
                }
                staged.add(part to File(dir, spec.targetName))
            }

            val metaPart = File(dir, "$META_FILE_NAME.part")
            val metaJson = JSONObject().apply {
                put("tag", release.tag)
                put("version", release.version)
                put("channel", release.channel)
                put("jsSha256", release.jsSha256)
                put("wasmSha256", release.wasmSha256)
                put("updatedAtMs", System.currentTimeMillis())
            }
            FileOutputStream(metaPart).use { it.write(metaJson.toString().toByteArray(Charsets.UTF_8)) }
            staged.add(metaPart to File(dir, META_FILE_NAME))

            for ((part, target) in staged) {
                val bak = File(dir, "${target.name}.bak")
                bak.delete()
                if (target.exists()) {
                    if (!target.renameTo(bak)) {
                        rollbackBackups(backups)
                        return UpdateResult(false, "Không thể sao lưu ${target.name} cũ")
                    }
                    backups.add(bak to target)
                }
                if (!part.renameTo(target)) {
                    rollbackBackups(backups)
                    return UpdateResult(false, "Không thể lưu ${target.name}")
                }
            }
            for ((bak, _) in backups) {
                bak.delete()
            }

            prefs(context).edit()
                .putString(KEY_VERSION, release.version)
                .putString(KEY_CHANNEL, release.channel)
                .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                .apply()

            val infoLabel = displayName(context)
            EngineInfoRepository.update(infoLabel, "Stockfish ${release.version}")
            notifyReloadListeners()
            return UpdateResult(
                success = true,
                message = "Đã tải & lưu $infoLabel",
                version = release.version,
                updated = true
            )
        } catch (_: Throwable) {
            rollbackBackups(backups)
            return UpdateResult(false, "Lỗi khi lưu file engine vào máy")
        } finally {
            for ((part, _) in staged) {
                if (part.exists()) part.delete()
            }
            for ((bak, _) in backups) {
                if (bak.exists()) bak.delete()
            }
        }
    }

    private fun rollbackBackups(backups: List<Pair<File, File>>) {
        for ((bak, target) in backups.asReversed()) {
            try {
                if (target.exists()) target.delete()
                if (bak.exists()) bak.renameTo(target)
            } catch (_: Throwable) {
            }
        }
    }

    fun clearDownloadedEngine(context: Context): Boolean {
        if (!updateInProgress.compareAndSet(false, true)) return false
        try {
            val dir = engineDir(context)
            NativeEngineManager.readDownloadedNnueMeta(dir)?.let { dl ->
                File(dir, dl.fileName).delete()
                File(dir, "${dl.fileName}.verified").delete()
                File(dir, "${dl.fileName}.part").delete()
                File(dir, "${dl.fileName}.bak").delete()
            }
            File(dir, NativeEngineManager.NNUE_META_FILE).delete()
            for (name in ENGINE_FILES + META_FILE_NAME) {
                File(dir, name).delete()
                File(dir, "$name.part").delete()
                File(dir, "$name.bak").delete()
            }
            prefs(context).edit()
                .remove(KEY_VERSION)
                .remove(KEY_CHANNEL)
                .apply()
            EngineInfoRepository.update(displayName(context), "Bundled")
            notifyReloadListeners()
            if (NativeEngineManager.hasNativeBinary(context) &&
                NativeEngineManager.hasBundledNnueAsset(context)
            ) {
                NativeEngineManager.prewarmAsync(context)
            }
            return true
        } finally {
            updateInProgress.set(false)
        }
    }

    private fun notifyReloadListeners() {
        for (listener in reloadListeners) {
            try {
                listener()
            } catch (_: Throwable) {
            }
        }
    }

    private fun readMeta(context: Context): JSONObject? {
        return try {
            val file = File(engineDir(context), META_FILE_NAME)
            if (!file.isFile || file.length() > 16 * 1024) return null
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            null
        }
    }

    private fun isUnmeteredConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: SecurityException) {
            false
        }
    }

    private fun downloadVerified(
        urlStr: String,
        expectedSha256: String,
        expectedSizeHint: Long,
        target: File,
        onBytes: ((read: Long, total: Long) -> Unit)? = null
    ): Boolean {
        val digest = downloadVerifiedPrefix(
            urlStr = urlStr,
            expectedPrefixSha256 = "",
            expectedFullSha256 = expectedSha256,
            expectedSizeHint = expectedSizeHint,
            target = target,
            onBytes = onBytes
        )
        return digest != null
    }

    private fun downloadVerifiedPrefix(
        urlStr: String,
        expectedPrefixSha256: String,
        expectedFullSha256: String,
        expectedSizeHint: Long,
        target: File,
        onBytes: ((read: Long, total: Long) -> Unit)? = null
    ): String? {
        val conn = openHttpsWithRedirects(urlStr)
        try {
            if (conn.responseCode != 200) return null
            val headerLen = conn.contentLengthLong
            val expectedLen = if (headerLen > 0L) headerLen else expectedSizeHint
            if (expectedLen > MAX_ASSET_BYTES) return null

            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var lastNotifyMs = 0L
            var lastPct = -1

            FileOutputStream(target).use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ASSET_BYTES) return null
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)

                        if (onBytes != null) {
                            val now = System.currentTimeMillis()
                            val pct = if (expectedLen > 0L) ((total * 100L) / expectedLen).toInt() else -1
                            if (now - lastNotifyMs >= PROGRESS_INTERVAL_MS || (pct >= 0 && pct != lastPct && pct % 5 == 0)) {
                                lastNotifyMs = now
                                lastPct = pct
                                onBytes(total, expectedLen)
                            }
                        }
                    }
                }
            }
            if (total <= 0L) return null
            if (headerLen > 0L && total != headerLen) return null
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (expectedPrefixSha256.isNotEmpty() && !actual.startsWith(expectedPrefixSha256, ignoreCase = true)) {
                return null
            }
            if (expectedFullSha256.isNotEmpty() && !actual.equals(expectedFullSha256, ignoreCase = true)) {
                return null
            }
            onBytes?.invoke(total, total)
            return actual
        } catch (_: Throwable) {
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun openHttpsWithRedirects(initialUrl: String): HttpsURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            val validated = validateAssetUrl(currentUrl)
                ?: throw IOException("URL không nằm trong danh sách tin cậy")
            val conn = URL(validated).openConnection() as HttpsURLConnection
            conn.sslSocketFactory = tlsSocketFactory
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", "duckchess-android-engine-updater")
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, text/plain")
            conn.instanceFollowRedirects = false

            val code = conn.responseCode
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Chuyển hướng rỗng (HTTP $code)")
                }
                currentUrl = URI(validated).resolve(location.trim()).toString()
                continue
            }
            return conn
        }
        throw IOException("Quá nhiều lần chuyển hướng")
    }

    internal fun validateAssetUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Throwable) {
            return null
        }
        if (uri.scheme?.lowercase(Locale.US) != "https") return null
        if (uri.userInfo != null || uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host?.lowercase(Locale.US) ?: return null
        if (host !in ALLOWED_HOSTS) return null
        val path = uri.rawPath ?: return null
        if (path.contains("..") || path.contains("//")) return null
        return trimmed
    }

    internal fun extractSha256(raw: String): String? {
        val cleaned = raw.trim().removePrefix("sha256:").lowercase(Locale.US)
        return cleaned.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    internal fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, if (mb >= 10.0) "%.1f MB" else "%.2f MB", mb)
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }

    internal fun extractVersion(tag: String): String =
        Regex("\\d+(?:\\.\\d+)*").find(tag.trim().removePrefix("v").removePrefix("V"))?.value ?: ""

    internal fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').mapNotNull { it.toIntOrNull() }
        val l = local.split('.').mapNotNull { it.toIntOrNull() }
        if (r.isEmpty() || l.isEmpty()) return false
        val len = maxOf(r.size, l.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    private fun buildTls12Factory(): SSLSocketFactory {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, null, null)
        return object : SSLSocketFactory() {
            override fun getDefaultCipherSuites(): Array<String> = ctx.socketFactory.defaultCipherSuites
            override fun getSupportedCipherSuites(): Array<String> = ctx.socketFactory.supportedCipherSuites
            override fun createSocket(): java.net.Socket = harden(ctx.socketFactory.createSocket())
            override fun createSocket(host: String?, port: Int): java.net.Socket =
                harden(ctx.socketFactory.createSocket(host, port))
            override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): java.net.Socket =
                harden(ctx.socketFactory.createSocket(host, port, localHost, localPort))
            override fun createSocket(address: java.net.InetAddress?, port: Int): java.net.Socket =
                harden(ctx.socketFactory.createSocket(address, port))
            override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): java.net.Socket =
                harden(ctx.socketFactory.createSocket(address, port, localAddress, localPort))
            override fun createSocket(s: java.net.Socket?, host: String?, port: Int, autoClose: Boolean): java.net.Socket =
                harden(ctx.socketFactory.createSocket(s, host, port, autoClose))
            private fun harden(socket: java.net.Socket): java.net.Socket {
                if (socket is SSLSocket) {
                    val modern = (socket.supportedProtocols ?: emptyArray())
                        .filter { it == "TLSv1.3" || it == "TLSv1.2" }
                    socket.enabledProtocols = if (modern.isNotEmpty()) modern.toTypedArray() else arrayOf("TLSv1.2")
                }
                return socket
            }
        }
    }
}
