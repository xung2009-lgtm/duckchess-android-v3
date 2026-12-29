package com.duckchess.live

import com.duckchess.live.engine.EngineUpdateManager
import com.duckchess.live.model.EloScale
import com.duckchess.live.model.EngineInfoRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineUpdateTest {
    @Test
    fun versionComparisonWorks() {
        assertTrue(EngineUpdateManager.isNewer("20.0.0", "19.0.2"))
        assertTrue(EngineUpdateManager.isNewer("19.0.3", "19.0.2"))
        assertTrue(EngineUpdateManager.isNewer("19.1", "19.0.2"))
        assertFalse(EngineUpdateManager.isNewer("19.0.2", "19.0.2"))
        assertFalse(EngineUpdateManager.isNewer("19.0.1", "19.0.2"))
        assertFalse(EngineUpdateManager.isNewer("", "19.0.2"))
        assertEquals("19.0.2", EngineUpdateManager.extractVersion("v19.0.2"))
    }

    @Test
    fun uciNameMapsToReadableEngineLabel() {
        assertEquals("SF19 Full WASM", EngineInfoRepository.fromUciName("Stockfish 19 WASM").label)
        assertEquals("SF19 Lite WASM", EngineInfoRepository.fromUciName("Stockfish 19 Lite WASM").label)
        val asm = EngineInfoRepository.fromUciName("Stockfish 19 Lite ASM.JS")
        assertEquals("SF19 ASM (dự phòng)", asm.label)
        assertTrue(asm.isFallback)
        val native = EngineInfoRepository.fromUciName("Stockfish 19", isNative = true)
        assertEquals("Native SF19", native.label)
        assertTrue(native.isNative)

        val nativeDev = EngineInfoRepository.fromUciName(
            raw = "Stockfish dev-20261228-2d917461",
            isNative = true,
            simdTag = "DOTPROD",
            nnueName = "nn-36f9fbc7c134.nnue"
        )
        assertEquals("Native SF Dev · DOTPROD (nn-36f9fbc7c134)", nativeDev.label)
        assertTrue(nativeDev.isNative)
        assertFalse(nativeDev.isFallback)
    }

    @Test
    fun urlAndDigestValidationRejectUnsafeInputs() {
        assertNotNull(EngineUpdateManager.validateAssetUrl("https://api.github.com/repos/nmrugg/stockfish.js/releases/latest"))
        assertNotNull(EngineUpdateManager.validateAssetUrl("https://github.com/nmrugg/stockfish.js/releases/download/v19.0.2/stockfish-19-lite-single.wasm"))
        assertNotNull(EngineUpdateManager.validateAssetUrl("https://tests.stockfishchess.org/api/nn/nn-36f9fbc7c134.nnue"))
        assertNotNull(EngineUpdateManager.validateAssetUrl("https://raw.githubusercontent.com/official-stockfish/Stockfish/master/src/evaluate.h"))
        assertNotNull(EngineUpdateManager.validateAssetUrl("https://media.githubusercontent.com/media/official-stockfish/networks/master/nn-36f9fbc7c134.nnue"))
        assertNull(EngineUpdateManager.validateAssetUrl("http://github.com/nmrugg/stockfish.js/releases/download/v19.0.2/stockfish.wasm"))
        assertNull(EngineUpdateManager.validateAssetUrl("http://tests.stockfishchess.org/api/nn/nn-36f9fbc7c134.nnue"))
        assertNull(EngineUpdateManager.validateAssetUrl("https://evil.example.com/stockfish.wasm"))
        assertNull(EngineUpdateManager.validateAssetUrl("https://github.com/../escape"))

        val validSha = "sha256:ee4f115bdb2d32cadf96cada104a05b5ec257d7ad6f57582190b49bc71f096de"
        assertEquals(
            "ee4f115bdb2d32cadf96cada104a05b5ec257d7ad6f57582190b49bc71f096de",
            EngineUpdateManager.extractSha256(validSha)
        )
        assertNull(EngineUpdateManager.extractSha256("sha256:short"))
        assertNull(EngineUpdateManager.extractSha256(""))
    }

    @Test
    fun formatBytesReadable() {
        assertEquals("512 B", EngineUpdateManager.formatBytes(512L))
        assertEquals("28 KB", EngineUpdateManager.formatBytes(28_360L))
        assertEquals("1.76 MB", EngineUpdateManager.formatBytes(1_845_971L))
        assertEquals("94.6 MB", EngineUpdateManager.formatBytes(99_169_054L))
    }

    @Test
    fun fallbackReasonPreservedInRepository() {
        EngineInfoRepository.update(
            label = "SF19 ASM (dự phòng)",
            rawName = "Stockfish 19 Lite ASM.JS",
            isFallback = true,
            fallbackReason = "blob: out of memory | stream: startup timeout 90s"
        )
        assertTrue(EngineInfoRepository.current.isFallback)
        assertEquals(
            "blob: out of memory | stream: startup timeout 90s",
            EngineInfoRepository.current.fallbackReason
        )
    }

    @Test
    fun eloScaleReachesMaxUnrestrictedStrengthAndFullRange() {
        assertEquals(1320, EloScale.eloForProgress(0))
        assertEquals(3170, EloScale.eloForProgress(EloScale.STEP_3170))
        assertEquals(3190, EloScale.eloForProgress(EloScale.STEP_3190))
        assertNull(EloScale.eloForProgress(EloScale.MAX_PROGRESS))
        assertEquals(EloScale.MAX_PROGRESS, EloScale.progressForElo(null))
        assertEquals(EloScale.STEP_3190, EloScale.progressForElo(3190))
        assertEquals(EloScale.STEP_3170, EloScale.progressForElo(3170))
        assertEquals(0, EloScale.progressForElo(1320))
        assertEquals("Tối đa (~3600+)", EloScale.formatLabel(null))
        assertEquals("3190", EloScale.formatLabel(3190))

        for (p in 0..EloScale.MAX_PROGRESS) {
            val mappedElo = EloScale.eloForProgress(p)
            assertEquals("Round-trip mismatch at progress=$p", p, EloScale.progressForElo(mappedElo))
        }
    }
}
