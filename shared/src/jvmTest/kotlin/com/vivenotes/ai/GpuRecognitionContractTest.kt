package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.picturereading.LayoutRegion
import com.vivenotes.picturereading.pictureRegions
import com.vivenotes.platform.ChildJvm
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Color
import org.jetbrains.skia.Font
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Convert to text's graphs on this computer's own graphics card against the processor. The pinned
 * plugin is installed as the app installs it ([GpuRuntimeFixture]; skipped without it), and the
 * accelerator decides as the app's does, in a JVM of its own. The engine it serves reads a printed
 * picture with the same text in the same places as an engine on the processor, and the layout
 * model, when the development profile has it, finds the same regions: on the card when it adopts
 * one, and on the processor — the app's fallback, as on a CI runner — when it does not, with no
 * graph opened on a card then. The times are printed, not judged. Opening graphs on the card prints
 * no ONNX Runtime warnings into the app's output: those it gives there are about work it keeps on
 * the processor on purpose. Its device discovery's warnings are about the computer, not the graphs.
 */
class GpuRecognitionContractTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun aPictureReadsTheSameOnTheAdoptedCardAsOnTheProcessor() {
        GpuRuntimeFixture.installedLibrary(temporary.root)
        val models = File(temporary.root, AiModelStore.DIRECTORY)
        linkLayoutModel(models)
        val output = File(temporary.root, "probe.log")
        val process = ProcessBuilder(ChildJvm.command(GpuRecognitionProbe::class.java, "1g", listOf(models.absolutePath)))
            .directory(temporary.root).redirectErrorStream(true).redirectOutput(output).start()
        try {
            assertTrue("the probe timed out", process.waitFor(240, TimeUnit.SECONDS))
            val text = output.readText()
            text.lines().filter { it.startsWith("probe ") || "[ai]" in it }.forEach(::println)
            assertEquals(text.takeLast(6000), 0, process.exitValue())
            assertTrue(text.takeLast(6000), "probe done" in text.lines())
            val adopted = "outcome=${GpuOutcome.Faster}," in text.lines().first { it.startsWith("probe verdict ") }
            val onCard = text.lines().filter { "[ai] opened" in it && " session on " in it }
            assertTrue(text.takeLast(6000), if (adopted) onCard.any { "opened Text session on " in it } else onCard.isEmpty())
            val warnings = graphWarnings(text)
            assertTrue("ONNX Runtime warned:\n${warnings.joinToString("\n")}", warnings.isEmpty())
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    /**
     * A warning from ONNX Runtime's device discovery names something it found odd about the
     * computer as it starts, card or no card — on an Azure VM, a display that is no PCI device — so
     * it is no warning about the graphs.
     */
    @Test
    fun onlyWarningsAboutTheGraphsCount() {
        val output = """
            2026-12-03 08:24:55.203426110 [W:onnxruntime:ort-java, device_discovery.cc:95 GetPciBusId] Skipping pci_bus_id for PCI path at "/sys/devices/LNXSYSTM:00/LNXSYBUS:00/ACPI0004:00/MSFT1000:00/5620e0c7-8062-4dce-aeb7-520c7ef76171" because filename "5620e0c7-8062-4dce-aeb7-520c7ef76171" did not match expected pattern of [0-9a-f]+:[0-9a-f]+:[0-9a-f]+[.][0-9a-f]+
            2026-12-03 08:24:56.000000000 [W:onnxruntime:, session_state.cc:1316 VerifyEachNodeIsAssignedToAnEp] Some nodes were not assigned to the preferred execution providers
            ViveNotes DEBUG [ai] opened Text session on NVIDIA GeForce RTX 4080 SUPER
        """.trimIndent()
        assertEquals(listOf(output.lines()[1]), graphWarnings(output))
    }

    /** ONNX Runtime's warnings in [output], but for its device discovery's. */
    private fun graphWarnings(output: String): List<String> =
        output.lines().filter { "[W:onnxruntime" in it && "device_discovery.cc" !in it }

    /** The development profile's PP-DocLayoutV3, linked into [models], when it has the whole package. */
    private fun linkLayoutModel(models: File) {
        val profile = System.getProperty("vivenotes.test.formulaModels")?.let(::File) ?: return
        val seeds = AiModelCatalog.pictureLayoutArtifacts.map { artifact ->
            File(profile, "${AiModelStore.PICTURE_LAYOUT_SLOT}/${artifact.fileName}").takeIf { it.length() == artifact.bytes } ?: return
        }
        val slot = File(models, AiModelStore.PICTURE_LAYOUT_SLOT).apply { mkdirs() }
        seeds.forEach { seed ->
            val target = File(slot, seed.name).toPath()
            runCatching { Files.createLink(target, seed.toPath()) }.getOrElse { Files.copy(seed.toPath(), target) }
        }
    }
}

/**
 * The app's engine as the accelerator serves it — on the card it adopts, else on the processor —
 * against one on the processor, over the models directory `args[0]`. Exits normally, so a driver
 * that crashes on the way out fails the test as it would crash the app.
 */
object GpuRecognitionProbe {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking<Unit> {
        val log = DebugLog(enabled = true)
        val models = AiModelStore(File(args.single()), log = log)
        withTimeout(120_000) {
            models.state.first { state ->
                state.gpuRuntime !is AiModelInstallState.Verifying && state.pictureLayout !is AiModelInstallState.Verifying &&
                    state.handwritingText !is AiModelInstallState.Verifying
            }
        }
        check(models.state.value.gpuRuntime == AiModelInstallState.Installed) { "the runtime did not verify: ${models.state.value.gpuRuntime}" }
        val accelerator = GpuAccelerator(models, InMemoryAiModelPreferences(), log)
        check(accelerator.device() == null) { "a card before its self-test" }
        val verdict = withTimeout(150_000) { accelerator.state.first { it is GpuAcceleration.Tested } as GpuAcceleration.Tested }.verdict
        println("probe verdict $verdict")
        val processor = OnnxInkRecognitionEngine(models)
        // On the card it adopted, or — with none — on the processor, as the app falls back.
        val accelerated = OnnxInkRecognitionEngine(models, log = log, graphicsCard = accelerator)
        try {
            picture().use { picture ->
                val expected = processor.recognizeImageText(picture)
                val read = accelerated.recognizeImageText(picture)
                check(expected.lines.size == 3) { "the processor read ${expected.text}" }
                check(read.lines.map { it.text } == expected.lines.map { it.text }) { "the accelerated engine read ${read.text}, the processor ${expected.text}" }
                read.lines.zip(expected.lines).forEach { (line, reference) ->
                    val stray = line.corners.zip(reference.corners).maxOf { (a, b) -> a.distanceTo(b) }
                    check(stray <= 1.5f) { "\"${line.text}\" is $stray px from where the processor found it" }
                    check(abs(line.confidence - reference.confidence) <= 0.01f) { "\"${line.text}\": ${line.confidence} against ${reference.confidence}" }
                }
                println("probe picture: processor %.1f ms, accelerated %.1f ms".format(Locale.ROOT,
                    median { processor.recognizeImageText(picture) }, median { accelerated.recognizeImageText(picture) }))
            }
            if (models.installedPictureLayoutFile() != null) {
                page().use { page ->
                    val expected = regions(checkNotNull(processor.detectLayout(page)), page)
                    val found = regions(checkNotNull(accelerated.detectLayout(page)), page)
                    check(expected.isNotEmpty()) { "the processor found no regions" }
                    check(found.map { it.kind } == expected.map { it.kind }) { "the accelerated engine found $found, the processor $expected" }
                    found.zip(expected).forEach { (region, reference) ->
                        val stray = listOf(region.box.left - reference.box.left, region.box.top - reference.box.top,
                            region.box.right - reference.box.right, region.box.bottom - reference.box.bottom).maxOf { abs(it) }
                        check(stray <= 2f) { "$region is $stray px from $reference" }
                    }
                    println("probe layout: processor %.1f ms, accelerated %.1f ms".format(Locale.ROOT,
                        median { processor.detectLayout(page) }, median { accelerated.detectLayout(page) }))
                }
            } else {
                println("probe layout: no layout model in the development profile")
            }
        } finally {
            processor.close()
            accelerated.close()
        }
        accelerator.close()
        models.close()
        println("probe done")
    }

    /** The regions the page is read by, in reading order. */
    private fun regions(rows: List<com.vivenotes.picturereading.LayoutDetection>, page: Image): List<LayoutRegion> =
        pictureRegions(rows, page.width, page.height).sortedBy { it.rank }

    /** The median of five warm runs of [block], in milliseconds. */
    private suspend fun median(block: suspend () -> Unit): Double {
        block()
        return List(5) {
            val start = System.nanoTime()
            block()
            (System.nanoTime() - start) / 1e6
        }.sorted()[2]
    }

    private fun picture(): Image = textImage(760, 340, 48f,
        listOf("Release notes", "Search covers pictures", "Known issue").mapIndexed { index, line -> Triple(line, 32f, 80f + index * 96f) })

    /** A printed page: a title, then a paragraph of three lines. */
    private fun page(): Image {
        val typeface = textTypeface()
        val paint = Paint().apply {
            color = Color.BLACK
            isAntiAlias = true
        }
        return raster(1200, 520) { canvas ->
            canvas.clear(Color.WHITE)
            canvas.drawString("Reading Pictures", 60f, 110f, Font(typeface, 60f), paint)
            val body = Font(typeface, 34f)
            listOf(
                "The classical problem of the calculus of variations is",
                "that of finding a function on an interval minimizing",
                "a functional of the form shown below.",
            ).forEachIndexed { index, text -> canvas.drawString(text, 60f, 230f + index * 56f, body, paint) }
        }
    }
}
