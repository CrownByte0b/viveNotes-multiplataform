package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import com.vivenotes.platform.ChildJvm
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecognitionStartupTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun constructionCloseAndRejectedWorkDoNotInitializeOnnxInAFreshProcess() {
        val directory = temporary.newFolder("cold")
        val output = File(directory, "process.log")
        val javaName = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/$javaName").absolutePath,
            "--enable-native-access=ALL-UNNAMED", "-Djava.awt.headless=true", "-Xlog:class+init=info",
            "-cp", System.getProperty("java.class.path"), RecognitionUnusedProcess::class.java.name,
            directory.absolutePath,
        ).redirectErrorStream(true).redirectOutput(output).start()
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS), "Cold recognition process timed out")
            val text = output.readText()
            assertEquals(0, process.exitValue(), text.takeLast(6000))
            assertTrue(text.contains("unused recognition lifecycle passed"))
            assertTrue(text.contains("unused graphics card left alone"))
            val initialized = Regex("Initializing '([^']+)'").findAll(text).map { it.groupValues[1] }.toSet()
            assertTrue("com/vivenotes/ai/OnnxInkRecognitionEngine" in initialized, "Missing JVM initialization evidence")
            assertTrue("com/vivenotes/ai/GpuAccelerator" in initialized, "Missing graphics card initialization evidence")
            assertFalse("ai/onnxruntime/OrtEnvironment" in initialized, "Unused engine initialized ONNX environment")
            assertFalse("com/vivenotes/ai/GpuSelfTest" in initialized, "Unused graphics card ran its self-test here")
            assertFalse("ai/onnxruntime/OnnxRuntime" in initialized, "Unused engine loaded ONNX JNI")
            assertFalse("com/vivenotes/ai/NativeCtcDecoder" in initialized, "Unused engine prepared its text decoder")
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    /**
     * The self-test is a JVM started from [ChildJvm.java]. On Windows every JVM started without a
     * console has a console host as a child too, which is no self-test.
     */
    @Test
    fun onlyAJavaChildCountsAsASelfTest() {
        assertTrue(isJavaLauncher(ChildJvm.java().path))
        assertTrue(isJavaLauncher("""C:\Program Files\Java\jdk-27.0.1\bin\java.exe"""))
        assertTrue(isJavaLauncher("/usr/lib/jvm/java-27-openjdk/bin/java"))
        assertFalse(isJavaLauncher("""C:\Windows\System32\conhost.exe"""))
        assertFalse(isJavaLauncher("/usr/bin/javac"))
    }

    @Test
    fun concurrentFirstRequestsPrepareOnceAndReleaseTheirNativeSessions() = runBlocking {
        val events = Collections.synchronizedList(ArrayList<String>())
        val models = AiModelStore(temporary.newFolder("parallel"))
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { dispatcher ->
            val engine = OnnxInkRecognitionEngine(models, inferenceDispatcher = dispatcher, lanes = 2,
                inferenceThreads = 1, log = DebugLog(enabled = true) { events.add(it) })
            try {
                assertTrue(events.isEmpty())
                textImage(320, 64, 44f, listOf(Triple("hello", 16f, 48f))).use { image ->
                    val results = withTimeout(30_000) {
                        List(4) { async(dispatcher) { engine.recognizeText(image) } }.awaitAll()
                    }
                    assertTrue(results.first().text.contains("hello", ignoreCase = true))
                    assertTrue(results.all { it == results.first() })
                }
            } finally {
                engine.close()
                engine.close()
                models.close()
            }
            assertEquals(1, events.count { it.contains("native recognition runtime prepared") })
            assertEquals(1, events.count { it.contains("opened Text session") })
            assertEquals(1, events.count { it.contains("opened native CTC reduction session") })
            assertEquals(1, events.count { it.contains("closed Text session") })
            assertEquals(1, events.count { it.contains("closed native CTC reduction session") })
        }
    }

    @Test
    fun cancellationBeforeWorkerAdmissionDoesNotPrepareRecognition() = runTest {
        val events = ArrayList<String>()
        val models = AiModelStore(temporary.newFolder("cancelled"))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = OnnxInkRecognitionEngine(models, inferenceDispatcher = dispatcher,
            log = DebugLog(enabled = true) { events.add(it) })
        try {
            imageOf(8, 8) { _, _ -> WHITE }.use { image ->
                val pending = launch(dispatcher) { engine.recognizeText(image) }
                pending.cancelAndJoin()
            }
        } finally {
            engine.close()
            models.close()
        }
        assertTrue(events.isEmpty(), events.toString())
    }

    @Test
    fun failedFirstModelOpenCanRetryWithoutRepreparingTheRuntime() = runBlocking {
        val failNext = AtomicBoolean(false)
        val bundled = BundledModelFiles { name ->
            if (name == AiModelCatalog.TEXT_MODEL.fileName && failNext.compareAndSet(true, false)) {
                byteArrayOf(0).inputStream()
            } else BundledModelFiles.Classpath.open(name)
        }
        val models = AiModelStore(temporary.newFolder("retry"), bundled = bundled)
        withTimeout(30_000) { models.state.first { it.handwritingText != AiModelInstallState.Verifying } }
        val events = ArrayList<String>()
        val engine = OnnxInkRecognitionEngine(models, lanes = 1, inferenceThreads = 1,
            log = DebugLog(enabled = true) { events.add(it) })
        try {
            textImage(320, 64, 44f, listOf(Triple("hello", 16f, 48f))).use { image ->
                failNext.set(true)
                assertFailsWith<ai.onnxruntime.OrtException> { engine.recognizeText(image) }
                assertFalse(events.any { it.contains("opened Text session") })
                assertTrue(engine.recognizeText(image).text.contains("hello", ignoreCase = true))
            }
        } finally {
            engine.close()
            models.close()
        }
        assertEquals(1, events.count { it.contains("native recognition runtime prepared") })
        assertEquals(1, events.count { it.contains("opened Text session") })
        assertEquals(1, events.count { it.contains("closed Text session") })
    }

    @Test
    fun preparationLoggingRemainsOptIn() = runBlocking {
        val events = ArrayList<String>()
        val models = AiModelStore(temporary.newFolder("silent"))
        val engine = OnnxInkRecognitionEngine(models, lanes = 1, inferenceThreads = 1,
            log = DebugLog(enabled = false) { events.add(it) })
        try {
            textImage(320, 64, 44f, listOf(Triple("hello", 16f, 48f))).use { image ->
                assertTrue(engine.recognizeText(image).text.contains("hello", ignoreCase = true))
            }
        } finally {
            engine.close()
            models.close()
        }
        assertTrue(events.isEmpty())
    }
}

/** The fresh VM prevents another native test from hiding an eager initialization. */
object RecognitionUnusedProcess {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        // The runtime installed and the card adopted for this very computer: still nothing is read,
        // registered or started until a session asks for the card.
        val adopted = GpuVerdict(MessageDigest.getInstance("SHA-256").digest(gpuVerdictFingerprint().encodeToByteArray()).hex(),
            GpuOutcome.Faster, adapter = 0)
        val accelerator = GpuAccelerator(
            installs = MutableStateFlow(AiModelInstallState.Installed),
            installedLibrary = { File(args.single(), "libonnxruntime_providers_webgpu.so") },
            preferences = InMemoryAiModelPreferences(gpuVerdict = adopted),
            log = DebugLog(enabled = true),
            fingerprint = ::gpuVerdictFingerprint,
            selfTest = ChildJvmGpuSelfTest(),
            nameOf = { null },
            register = ::registerGpuRuntime,
            dispatcher = Dispatchers.IO,
        )
        val models = AiModelStore(File(args.single(), "models"))
        try {
            val engine = OnnxInkRecognitionEngine(models, graphicsCard = accelerator)
            engine.close()
            engine.close()
            imageOf(8, 8) { _, _ -> WHITE }.use { image ->
                assertFailsWith<IllegalStateException> { engine.recognizeText(image) }
                assertFailsWith<IllegalStateException> { engine.recognizeImageText(image) }
            }
            assertFailsWith<IllegalStateException> { engine.keepFormulaModelLoaded() }
        } finally {
            models.close()
        }
        println("unused recognition lifecycle passed")

        delay(500)
        check(accelerator.state.value == GpuAcceleration.Unknown) { "the accelerator acted by itself: ${accelerator.state.value}" }
        accelerator.close()
        // Windows gives every JVM started without a console a console host (conhost.exe) of its own.
        val started = ProcessHandle.current().children().filter { child -> child.info().command().map(::isJavaLauncher).orElse(true) }
        check(started.count() == 0L) { "a self-test process was started" }
        println("unused graphics card left alone")
    }
}

/** Whether [command], a process's executable as [ProcessHandle.Info.command] gives it, is a Java launcher. */
internal fun isJavaLauncher(command: String): Boolean =
    command.substringAfterLast('/').substringAfterLast('\\').lowercase() in setOf("java", "java.exe")
