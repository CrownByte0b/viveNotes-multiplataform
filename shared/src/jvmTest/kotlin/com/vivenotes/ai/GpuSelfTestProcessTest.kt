package com.vivenotes.ai

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.system.exitProcess

/**
 * The self-test's process as the accelerator sees it: one that hangs is killed, one that dies
 * without a report has failed, and only the self-test's own line is read as its report. The last
 * case runs the real self-test, which needs no graphics card to fail cleanly.
 */
class GpuSelfTestProcessTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun aSelfTestThatHangsIsKilledAndHasFailed() = runBlocking {
        val report = ChildJvmGpuSelfTest(timeoutMillis = 3_000, main = HangingSelfTest::class.java).test(temporary.newFile(), 1)
        assertEquals(GpuSelfTestReport(1, error = "no report after 3 s"), report)
        assertTrue("the hung process is gone", ProcessHandle.current().children().noneMatch { child ->
            child.info().commandLine().orElse("").contains(HangingSelfTest::class.java.name)
        })
    }

    @Test
    fun aSelfTestThatDiesWithoutAReportHasFailed() = runBlocking {
        val report = ChildJvmGpuSelfTest(main = CrashingSelfTest::class.java).test(temporary.newFile(), 0)
        assertEquals(GpuSelfTestReport(0, error = "exited with 3 before reporting"), report)
    }

    @Test
    fun whatNativeLibrariesPrintIsNoReport() = runBlocking {
        val report = ChildJvmGpuSelfTest(main = ChattySelfTest::class.java).test(temporary.newFile(), 0)
        assertEquals(ChattySelfTest.REPORT, report)
    }

    @Test
    fun aLibraryThatIsNotThePluginFailsTheTestAndNotTheApp() = runBlocking {
        val notAPlugin = temporary.newFile("libonnxruntime_providers_webgpu.so").apply { writeText("not a library") }
        val report = ChildJvmGpuSelfTest().test(notAPlugin, 0)
        assertEquals(0, report.adapter)
        assertTrue(report.toString(), report.candidates.isEmpty() && !report.measured)
        assertNotNull(report.toString(), report.error)
        assertTrue(report.toString(), report.error!!.startsWith("OrtException: "))
        assertEquals(GpuOutcome.Failed, gpuVerdict("k", listOf(report)) { null }.outcome)
    }
}

/** A self-test whose driver never returns. */
object HangingSelfTest {
    @JvmStatic
    fun main(args: Array<String>) {
        Thread.sleep(Long.MAX_VALUE)
    }
}

/** A self-test whose driver takes the process down before it reports. */
object CrashingSelfTest {
    @JvmStatic
    fun main(args: Array<String>) {
        println("{\"adapter\":0,\"processorMillis\":1.0}")
        exitProcess(3)
    }
}

/** A self-test whose native libraries print to stdout around its report. */
object ChattySelfTest {
    internal val REPORT = GpuSelfTestReport(
        adapter = 0,
        candidates = mapOf(0 to GpuCandidate(0x10de, 0x2702, discrete = true, pciSlot = "0000:01:00.0")),
        processorMillis = 44.9, graphicsMillis = 5.6, firstRunMillis = 46.0, difference = 2.1e-5,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        println("Warning: maxDynamicUniformBuffersPerPipelineLayout artificially reduced from 507904 to 16")
        println("{\"adapter\":7}")
        println(GpuSelfTest.REPORT + Json.encodeToString(REPORT))
        println("teardown chatter")
    }
}
