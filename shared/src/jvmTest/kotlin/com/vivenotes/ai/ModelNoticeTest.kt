package com.vivenotes.ai

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every model the app bundles or downloads is credited in `ai/NOTICE.md`, which ships with the app,
 * by the digest it is pinned to: a new or changed pin without its notice fails here.
 */
class ModelNoticeTest {
    private val notice = checkNotNull(ModelNoticeTest::class.java.getResourceAsStream("/ai/NOTICE.md")) {
        "ai/NOTICE.md is not on the classpath"
    }.use { it.readBytes().decodeToString() }

    @Test
    fun everyPinnedModelIsCreditedByItsDigest() {
        val pinned = AiModelCatalog.BUNDLED_TEXT.map { it.fileName to it.sha256 } +
            FormulaEngine.entries.flatMap { AiModelCatalog.formulaArtifacts(it) }.map { it.fileName to it.sha256 } +
            AiModelCatalog.pictureLayoutArtifacts.map { it.fileName to it.sha256 } +
            listOf(true, false).flatMap { windows -> AiModelCatalog.pictureReaderArtifacts(windows, arch = "amd64") }.map { it.fileName to it.sha256 } +
            listOf(true, false).flatMap { windows ->
                listOf("amd64", "aarch64").flatMap { arch -> AiModelCatalog.gpuRuntimeArtifacts(windows, arch) }
            }.map { it.fileName to it.sha256 }
        pinned.distinct().forEach { (name, sha256) ->
            assertTrue("$name ($sha256) is not credited in ai/NOTICE.md", sha256 in notice)
        }
    }

    /**
     * The ONNX Runtime the app runs is the one credited. Its version comes from the jar's manifest,
     * which is also where the graphics card's verdict reads it without loading the native runtime.
     */
    @Test
    fun theOnnxRuntimeCreditedIsTheOneShipped() {
        val version = ai.onnxruntime.OrtEnvironment::class.java.`package`?.implementationVersion
        assertTrue("the ONNX Runtime jar names no version", !version.isNullOrBlank())
        assertTrue("ai/NOTICE.md credits another ONNX Runtime than $version",
            "`com.microsoft.onnxruntime:onnxruntime:$version`" in notice)
        assertTrue(gpuVerdictFingerprint().startsWith("plugin ${AiModelCatalog.GPU_RUNTIME_VERSION}\nonnxruntime $version\n"))
        assertTrue(gpuVerdictFingerprint().endsWith("self-test $GPU_SELF_TEST_VERSION\n"))
    }
}
