package com.vivenotes.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The desktop models are pinned independently; legacy formula packages keep Android's pins.
 */
class AiModelCatalogTest {
    @Test
    fun smallUsesTheValidatedGithubReleaseWithoutChangingAndroidPackages() {
        val artifacts = AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetSmall)
        assertEquals(
            listOf(
                "unimernet-small-encoder-int8.onnx:61983109:4982c38cbed338e5bdc24420322128c63bef7199415eb8662c74a32fbdf665d8",
                "unimernet-small-decoder-int8.onnx:144912813:6fb715a5e9b840b0e4b8f9cb98dbe815f5563c18c49ed8938d630e145820140e",
                "unimernet-small-tokenizer.json:2140013:02c318d9cfa95bf323371762b8f838a82709530274d36dba6eca880f0add6cc4",
            ),
            artifacts.map { "${it.fileName}:${it.bytes}:${it.sha256}" },
        )
        artifacts.forEach { artifact ->
            assertEquals(
                "https://github.com/AquilaIgnis/viveNotes/releases/download/models-unimernet-small-v1/${artifact.fileName}",
                artifact.url,
            )
        }
        assertEquals(209_035_935L, AiModelCatalog.downloadBytes(FormulaEngine.UniMerNetSmall))
    }

    /** The `models-unimernet-base-v1` release's own `SHA256SUMS`; its tokenizer is Small's file. */
    @Test
    fun baseUsesItsGithubReleaseAndSmallsTokenizer() {
        val artifacts = AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetBase)
        assertEquals(
            listOf(
                "unimernet-base-encoder-int8.onnx:107799626:fdef71244c267e49e358d8c82ac417ffa8ec0ef39c897454a7fd867232c3edb4",
                "unimernet-base-decoder-int8.onnx:222430140:9acc9f8fa8856bd9de6835c32b93983ac29bd2603f23eac182661f452ba5e218",
                "unimernet-base-tokenizer.json:2140013:02c318d9cfa95bf323371762b8f838a82709530274d36dba6eca880f0add6cc4",
            ),
            artifacts.map { "${it.fileName}:${it.bytes}:${it.sha256}" },
        )
        artifacts.forEach { artifact ->
            assertEquals(
                "https://github.com/AquilaIgnis/viveNotes/releases/download/models-unimernet-base-v1/${artifact.fileName}",
                artifact.url,
            )
        }
        assertEquals(AiModelCatalog.UNIMERNET_SMALL_TOKENIZER.sha256, AiModelCatalog.UNIMERNET_BASE_TOKENIZER.sha256)
        assertEquals(332_369_779L, AiModelCatalog.downloadBytes(FormulaEngine.UniMerNetBase))
    }

    @Test
    fun formulaPackagesArePinnedToAndroidsArtifacts() {
        assertEquals(
            listOf(
                "unimernet-tiny-encoder-int8.onnx:29081861:cf6cc98a54c97254adee4e251f56af2da045062503663b001a254303dab2aa97",
                "unimernet-tiny-decoder-int8.onnx:82108192:b765a9c522f43cff7dcc6379e9c39dfc441d6ee189822cb71be8f5e7cd703a69",
                "pp-formulanet-tokenizer.json:2140014:2811d82701ec97c192fa256aa2b4516929373870ae660326cc5b1dc879b95ff2",
            ),
            AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetTiny).map { "${it.fileName}:${it.bytes}:${it.sha256}" },
        )
        assertEquals(
            listOf(
                "pp-formulanet-s.onnx:231878904:0ee32c7bfbd9e586364f89f71860476ccb5334e35674a61f3df5e0553d6a6dcc",
                "pp-formulanet-tokenizer.json:2140014:2811d82701ec97c192fa256aa2b4516929373870ae660326cc5b1dc879b95ff2",
            ),
            AiModelCatalog.formulaArtifacts(FormulaEngine.FormulaNetS).map { "${it.fileName}:${it.bytes}:${it.sha256}" },
        )
        AiModelCatalog.formulaArtifacts(FormulaEngine.UniMerNetTiny).dropLast(1).forEach { artifact ->
            assertTrue(artifact.url.startsWith(AiModelCatalog.UNIMERNET_RELEASE_URL), artifact.url)
            assertTrue(artifact.url.endsWith("/${artifact.fileName}"), artifact.url)
        }
    }

    @Test
    fun theBundledOcrIsTheCompletePpOcrV6SmallPackage() {
        assertEquals(
            listOf(
                "pp-ocrv6_small_rec.onnx:21159378:5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
                "ppocrv6_dict.txt:74947:b5f2bfe2bdd9448429e3e82b51c789775d9b42f2403d082b00662eb77e401c5d",
                "pp-ocrv6_small_det.onnx:9880512:d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e",
            ),
            AiModelCatalog.BUNDLED_TEXT.map { "${it.fileName}:${it.bytes}:${it.sha256}" },
        )
        assertEquals(31_114_837L, AiModelCatalog.bundledTextBytes)
    }

    /**
     * PaddleOCR-VL is offered on x86-64 only: ARM computers almost never have the graphics card of its
     * own it needs. Windows on ARM runs the x64 build, so it reports `amd64` and is offered it there.
     */
    @Test
    fun paddleOcrVlIsOfferedOnX8664Only() {
        val model = listOf(AiModelCatalog.PICTURE_READER_MODEL, AiModelCatalog.PICTURE_READER_PROJECTOR)
        listOf("amd64", "x86_64", "AMD64").forEach { arch ->
            assertEquals(model + AiModelCatalog.PICTURE_READER_RUNTIME_LINUX, AiModelCatalog.pictureReaderArtifacts(windows = false, arch), arch)
            assertEquals(model + AiModelCatalog.PICTURE_READER_RUNTIME_WINDOWS, AiModelCatalog.pictureReaderArtifacts(windows = true, arch), arch)
        }
        assertEquals(
            (model + AiModelCatalog.PICTURE_READER_RUNTIME_LINUX).sumOf(ModelArtifact::bytes),
            AiModelCatalog.pictureReaderBytes(windows = false, arch = "amd64"),
        )
        listOf(false, true).forEach { windows ->
            listOf("aarch64", "arm64", "riscv64", "x86").forEach { arch ->
                assertEquals(emptyList(), AiModelCatalog.pictureReaderArtifacts(windows, arch), "$arch windows=$windows")
                assertEquals(0L, AiModelCatalog.pictureReaderBytes(windows, arch), "$arch windows=$windows")
            }
        }
    }

    /** The `onnxruntime-ep-webgpu` 0.6.0 wheels as PyPI lists them, one for each platform the app is built for. */
    @Test
    fun theGpuRuntimeIsOneWebGpuWheelForEachBuiltPlatform() {
        assertEquals(
            listOf(
                "onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_x86_64.whl:7244584:791d991f2779ae23cdd273d4689413e798080cfa4b736012ec53da8cd14a7c79",
                "onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_x86_64.whl:7244584:791d991f2779ae23cdd273d4689413e798080cfa4b736012ec53da8cd14a7c79",
                "onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_aarch64.whl:6404194:974d8d2cdc280bdb962ef19a306e5bd98ed17bfdfd40c8f540010fb48283740a",
                "onnxruntime_ep_webgpu-0.6.0-py3-none-win_amd64.whl:18122790:00853e242f74f4b9072e1620bce9222547c2f988265eb674b5749680c8d62fb9",
            ),
            listOf(false to "amd64", false to "x86_64", false to "aarch64", true to "amd64")
                .map { (windows, arch) -> AiModelCatalog.gpuRuntimeArtifacts(windows, arch).single() }
                .map { "${it.fileName}:${it.bytes}:${it.sha256}" },
        )
        // No build of the app runs natively there, and no wheel exists for the rest.
        assertEquals(emptyList(), AiModelCatalog.gpuRuntimeArtifacts(windows = true, arch = "aarch64"))
        assertEquals(emptyList(), AiModelCatalog.gpuRuntimeArtifacts(windows = false, arch = "riscv64"))
        assertEquals(emptyList(), AiModelCatalog.gpuRuntimeArtifacts(windows = false, arch = "x86"))

        val pypiFile = Regex("^https://files\\.pythonhosted\\.org/packages/[0-9a-f]{2}/[0-9a-f]{2}/[0-9a-f]{60}/([^/]+\\.whl)$")
        listOf(AiModelCatalog.GPU_RUNTIME_LINUX, AiModelCatalog.GPU_RUNTIME_LINUX_ARM64, AiModelCatalog.GPU_RUNTIME_WINDOWS)
            .forEach { wheel ->
                assertEquals(wheel.fileName, pypiFile.matchEntire(wheel.url)?.groupValues?.get(1), wheel.url)
                assertTrue(wheel.archive, wheel.fileName)
            }
        assertEquals("WebGpuExecutionProvider", AiModelCatalog.GPU_RUNTIME_PROVIDER)
        // The self-test's verdict is kept per plugin version: the version has to be the wheels'.
        listOf(AiModelCatalog.GPU_RUNTIME_LINUX, AiModelCatalog.GPU_RUNTIME_LINUX_ARM64, AiModelCatalog.GPU_RUNTIME_WINDOWS)
            .forEach { wheel -> assertTrue("-${AiModelCatalog.GPU_RUNTIME_VERSION}-" in wheel.fileName, wheel.fileName) }
        assertEquals("7.2 MB", formatModelBytes(AiModelCatalog.GPU_RUNTIME_LINUX.bytes))
        assertEquals("18.1 MB", formatModelBytes(AiModelCatalog.GPU_RUNTIME_WINDOWS.bytes))
    }

    /** What the pane prints: decimal megabytes, as Android's short file sizes read. */
    @Test
    fun sizesReadAsAFileManagerWritesThem() {
        assertEquals("209 MB", formatModelBytes(AiModelCatalog.downloadBytes(FormulaEngine.UniMerNetSmall)))
        assertEquals("113 MB", formatModelBytes(AiModelCatalog.downloadBytes(FormulaEngine.UniMerNetTiny)))
        assertEquals("234 MB", formatModelBytes(AiModelCatalog.downloadBytes(FormulaEngine.FormulaNetS)))
        assertEquals("332 MB", formatModelBytes(AiModelCatalog.downloadBytes(FormulaEngine.UniMerNetBase)))
        assertEquals("31.1 MB", formatModelBytes(AiModelCatalog.bundledTextBytes))
        assertEquals("1 kB", formatModelBytes(1_416))
        assertEquals("100 MB", formatModelBytes(99_960_000))
    }

    /** "Give me the best"'s memory and graphics memory, in the binary units they are sold in. */
    @Test
    fun memoryReadsAsASystemMonitorWritesIt() {
        assertEquals("16 GB", formatMemoryBytes(16_376L * 1024 * 1024))
        assertEquals("30.5 GB", formatMemoryBytes(32_724_000_000L))
        assertEquals("8 GB", formatMemoryBytes(8L * 1024 * 1024 * 1024))
        assertEquals("3.5 GB", formatMemoryBytes(3_584L * 1024 * 1024))
        assertEquals("512 MB", formatMemoryBytes(536_870_912L))
        assertEquals("1 GB", formatMemoryBytes(1024L * 1024 * 1024))
    }

    /** Parameters as a model page writes them: millions for the Math models, billions from 950 M on. */
    @Test
    fun parametersReadAsAModelPageWritesThem() {
        assertEquals("107 M", formatParameters(FormulaEngine.UniMerNetTiny.parameterMillions))
        assertEquals("202 M", formatParameters(FormulaEngine.UniMerNetSmall.parameterMillions))
        assertEquals("949 M", formatParameters(949))
        assertEquals("1.0 B", formatParameters(950))
        assertEquals("1.0 B", formatParameters(1_000))
        // Hugging Face's "1.0B params" for PaddleOCR-VL-1.6's 958,588,736.
        assertEquals("1.0 B", formatParameters(PictureReaderModel.PARAMETER_MILLIONS))
        assertEquals("1.5 B", formatParameters(1_450))
        assertEquals("12.3 B", formatParameters(12_340))
    }
}
