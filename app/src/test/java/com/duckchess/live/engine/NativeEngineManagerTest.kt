package com.duckchess.live.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class NativeEngineManagerTest {
    @Test
    fun cpuFeatureParserAndSimdSelectorPreferFastestSupportedBinary() {
        val tempDir = Files.createTempDirectory("duckchess-abi-test").toFile()
        try {
            val simd = File(tempDir, NativeEngineManager.PRIMARY_LIB_NAME).apply { writeText("simd") }
            val nosimd = File(tempDir, NativeEngineManager.NOSIMD_LIB_NAME).apply { writeText("nosimd") }

            val dotprodCpu = NativeEngineManager.parseCpuFeatures(
                "processor\t: 0\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm asimddp"
            )
            assertTrue("asimddp" in dotprodCpu)
            val arm64Dotprod = NativeEngineManager.selectCandidatesFor(
                arrayOf("arm64-v8a", "armeabi-v7a"),
                dotprodCpu,
                tempDir
            )
            assertEquals(2, arm64Dotprod.size)
            assertEquals(simd.absolutePath, arm64Dotprod[0].file.absolutePath)
            assertEquals("DOTPROD", arm64Dotprod[0].simdTag)
            assertEquals(nosimd.absolutePath, arm64Dotprod[1].file.absolutePath)

            val oldArm64Cpu = NativeEngineManager.parseCpuFeatures(
                "Features : fp asimd evtstrm aes pmull sha1 sha2 crc32"
            )
            val arm64NoDotprod = NativeEngineManager.selectCandidatesFor(
                arrayOf("arm64-v8a"),
                oldArm64Cpu,
                tempDir
            )
            assertEquals(nosimd.absolutePath, arm64NoDotprod[0].file.absolutePath)
            assertEquals("NEON", arm64NoDotprod[0].simdTag)

            val x86Cpu = NativeEngineManager.parseCpuFeatures(
                "flags\t\t: fpu vme de pse tsc msr pae sse sse2 ssse3 sse4_1 sse4_2 popcnt"
            )
            val x86Order = NativeEngineManager.selectCandidatesFor(
                arrayOf("x86_64"),
                x86Cpu,
                tempDir
            )
            assertEquals(simd.absolutePath, x86Order[0].file.absolutePath)
            assertEquals("SSE4.1", x86Order[0].simdTag)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun parsesNativeMetaAndEvaluateHeaderMacro() {
        val metaJson = """
            {
              "engineName": "Stockfish dev-20261228-2d917461",
              "commit": "2d917461",
              "nnueFile": "nn-36f9fbc7c134.nnue",
              "nnuePrefixSha256": "36f9fbc7c134",
              "nnueFullSha256": "36f9fbc7c1340000000000000000000000000000000000000000000000000000",
              "nnueSizeBytes": 138360528,
              "nnueEmbedded": false
            }
        """.trimIndent()
        val parsed = NativeEngineManager.parseNativeMeta(metaJson)
        assertNotNull(parsed)
        assertEquals("nn-36f9fbc7c134.nnue", parsed!!.nnueFile)
        assertEquals("36f9fbc7c134", parsed.nnuePrefixSha256)
        assertFalse(parsed.nnueEmbedded)

        val header = """
            // comment
            #define EvalFileDefaultName "nn-36f9fbc7c134.nnue"
        """.trimIndent()
        assertEquals("nn-36f9fbc7c134.nnue", NativeEngineManager.extractEvalFileFromHeader(header))
        assertTrue(NativeEngineManager.isValidNnueFileName("nn-36f9fbc7c134.nnue"))
        assertFalse(NativeEngineManager.isValidNnueFileName("../evil.nnue"))
        assertEquals("36f9fbc7c134", NativeEngineManager.expectedPrefixFromName("nn-36f9fbc7c134.nnue"))
    }

    @Test
    fun sha256VerificationAndErrorDetectionWork() {
        val tempFile = Files.createTempFile("nn-test-", ".nnue").toFile()
        try {
            val payload = "stockfish-nnue-test-payload".toByteArray()
            tempFile.writeBytes(payload)
            val expectedFull = MessageDigest.getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }
            val prefix = expectedFull.substring(0, 12)

            assertEquals(expectedFull, NativeEngineManager.computeAndVerifySha256(tempFile, expectedFull, prefix))
            assertNull(NativeEngineManager.computeAndVerifySha256(tempFile, "0".repeat(64), prefix))
            assertNull(NativeEngineManager.computeAndVerifySha256(tempFile, "", "ffffffffffff"))

            assertTrue(NativeEngineManager.containsNnueError("ERROR: The network file nn-bad.nnue was not loaded successfully."))
            assertFalse(NativeEngineManager.containsNnueError("info string NNUE evaluation using nn-36f9fbc7c134.nnue"))
        } finally {
            tempFile.delete()
        }
    }
}
