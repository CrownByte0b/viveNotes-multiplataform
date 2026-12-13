package com.vivenotes.desktop

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class CiTestDiagnosticsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun ciWorkflowsGiveNativeUiSuitesExclusiveDesktopAccessAndBoundedDiagnostics() {
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val workflows = mapOf(
            "desktop-tests.yml" to 2, "flatpak.yml" to 1, "appimage.yml" to 1, "windows-msi.yml" to 1,
        )
        for ((name, expectedSteps) in workflows) {
            val workflow = File(root, ".github/workflows/$name").readText()
            val steps = workflow.split("      - ").filter {
                it.contains(":shared:jvmTest") && it.contains(":desktopApp:test")
            }
            assertEquals(expectedSteps, steps.size, "$name JVM verification steps")
            for (step in steps) {
                val command = step.lineSequence().single {
                    it.contains(":shared:jvmTest") && it.contains(":desktopApp:test")
                }.trim().split(Regex("\\s+"))
                assertTrue(command.containsAll(listOf("--no-parallel", "--max-workers=1")),
                    "$name: native UI test JVMs share one desktop and must run serially")
                assertTrue(command.containsAll(listOf("--console=plain", "--continue")),
                    "$name: report progress and collect failures from every suite")
                val initIndex = command.indexOf("--init-script")
                assertTrue(initIndex >= 0, "$name: use the CI progress and timeout init script")
                assertEquals(".github/scripts/ci-tests.init.gradle", command.getOrNull(initIndex + 1), name)
                assertTrue(Regex("timeout-minutes: (?:[12][0-9]|30)\\b").containsMatchIn(step),
                    "$name: bound the verification step to 10–30 minutes")
            }
            assertTrue(workflow.contains("shared/build/test-results/"), name)
            assertTrue(workflow.contains("desktopApp/build/test-results/"), name)
        }
    }

    /**
     * The graphics card tests skip without the WebGPU plugin or without lavapipe, so the job that
     * runs them on a hosted runner has the plugin downloaded, installs lavapipe and checks that it
     * is the Vulkan device before running them, with the same progress, timeout and reports as the
     * desktop tests.
     */
    @Test
    fun theWebGpuJobRunsTheGraphicsCardTestsOnLavapipeWithThePluginDownloaded() {
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val workflow = File(root, ".github/workflows/desktop-tests.yml").readText()
        val job = workflow.substringAfter("\n  webgpu:\n", "").let { rest ->
            Regex("\n  [a-z][a-z0-9-]*:\n").find(rest)?.let { rest.substring(0, it.range.first) } ?: rest
        }
        assertTrue(job.isNotEmpty(), "desktop-tests.yml has a webgpu job")
        assertTrue(job.contains("runs-on: ubuntu-latest"), job)
        assertTrue(job.contains("VIVE_GPU_RUNTIME_DOWNLOAD: \"1\""), "the plugin is downloaded, not skipped")
        assertTrue(job.contains("libvulkan1") && job.contains("mesa-vulkan-drivers"), "the loader and lavapipe are installed")
        assertTrue(job.contains("vulkaninfo --summary") && job.contains("llvmpipe"), "lavapipe is checked to be the device")
        // Ubuntu 26.04 names lavapipe's manifest without the architecture; the first glob missed it.
        val manifest = Regex("""ls (/usr/share/vulkan/icd\.d/\S+)""").find(job)?.groupValues?.get(1)
        assertTrue(manifest != null, "the check lists lavapipe's manifest")
        val matcher = FileSystems.getDefault().getPathMatcher("glob:$manifest")
        for (name in listOf("lvp_icd.json", "lvp_icd.x86_64.json")) {
            assertTrue(matcher.matches(Path.of("/usr/share/vulkan/icd.d", name)), "$manifest finds $name")
        }
        assertTrue(job.contains("./.github/actions/one-note-converter"), "shared's resources build the OneNote converter")
        val steps = job.split("      - ")
        val run = steps.single { it.contains(":shared:jvmTest") }
        val command = run.lineSequence().single { it.contains(":shared:jvmTest") }.trim().split(Regex("\\s+"))
        assertTrue(command.containsAll(listOf("'com.vivenotes.ai.Gpu*'", "'com.vivenotes.ai.VulkanDevicesTest'")), run)
        assertTrue(command.containsAll(listOf("--console=plain", "--continue")), run)
        assertEquals(".github/scripts/ci-tests.init.gradle", command.getOrNull(command.indexOf("--init-script") + 1), run)
        assertTrue(Regex("timeout-minutes: (?:[12][0-9]|30)\\b").containsMatchIn(run), "bound the test step to 10–30 minutes")
        assertTrue(steps.indexOf(run) > steps.indexOfFirst { it.contains("vulkaninfo --summary") }, "lavapipe is checked first")
        assertTrue(job.contains("shared/build/test-results/"), "the reports are uploaded")
    }

    /**
     * On 2026-12-13 the runner's Microsoft package repository answered 403, so `apt-get update`
     * exited 100 and the Linux desktop tests failed before running. CI installs only Ubuntu
     * packages, so every workflow refreshes apt through the script, which drops that repository first.
     */
    @Test
    fun aptUpdatesSkipTheRunnersMicrosoftRepository() {
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val installing = File(root, ".github/workflows").listFiles { file -> file.extension == "yml" }!!
            .filter { it.readText().contains("apt-get install") }
        assertEquals(setOf("appimage.yml", "attach-release-artifacts.yml", "desktop-tests.yml", "flatpak.yml"),
            installing.map { it.name }.toSet())
        for (workflow in installing) {
            val text = workflow.readText()
            assertFalse(text.contains("apt-get update"), "${workflow.name} must refresh apt through apt-update.sh")
            val installs = Regex("apt-get install").findAll(text).map { it.range.first }.toList()
            val updates = Regex("sh \\.github/scripts/apt-update\\.sh\\n").findAll(text).map { it.range.first }.toList()
            assertEquals(installs.size, updates.size, "${workflow.name}: one apt update per install")
            for ((update, install) in updates.zip(installs)) assertTrue(update < install, "${workflow.name}: update first")
        }
        val script = File(root, ".github/scripts/apt-update.sh").readText()
        val drop = script.indexOf("xargs -r sudo rm -f")
        assertTrue(script.contains("grep -l 'packages\\.microsoft\\.com' /etc/apt/sources.list.d/*"), script)
        assertTrue(drop >= 0 && drop < script.indexOf("sudo apt-get update"), script)
        assertTrue(script.lineSequence().any { it.trim() == "set -eu" }, "a failing Ubuntu archive still fails the step")
    }

    @Test
    fun ciInitScriptReportsTestProgressAndStopsAStalledTestWorker() {
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"))
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val fixture = temp.newFolder("ci-test-diagnostics")
        File(fixture, "settings.gradle").writeText("rootProject.name = 'ci-test-diagnostics'\n")
        val junit = File(org.junit.Test::class.java.protectionDomain.codeSource.location.toURI())
        val hamcrest = File(org.hamcrest.Matcher::class.java.protectionDomain.codeSource.location.toURI())
        File(fixture, "build.gradle").writeText("""
            plugins { id 'java' }
            dependencies { testImplementation files('${junit.invariantSeparatorsPath}', '${hamcrest.invariantSeparatorsPath}') }
            tasks.test {
                useJUnit()
                doFirst {
                    assert timeout.get() == java.time.Duration.ofMinutes(10)
                    assert testLogging.events*.name().containsAll(['STARTED', 'PASSED', 'SKIPPED', 'FAILED'])
                }
            }
        """.trimIndent())
        val source = File(fixture, "src/test/java/ProgressTest.java").apply { parentFile.mkdirs() }
        source.writeText("""
            public class ProgressTest {
                @org.junit.Test public void completes() { }
            }
        """.trimIndent())
        val log = File(fixture, "probe.log")
        val init = File(root, ".github/scripts/ci-tests.init.gradle")
        assertEquals(0, runGradle(fixture, log, init), log.readText())
        assertTrue(log.readText().contains("ProgressTest > completes STARTED"), log.readText())
        assertTrue(log.readText().contains("ProgressTest > completes PASSED"), log.readText())

        source.writeText("""
            public class ProgressTest {
                @org.junit.Test public void blocks() throws Exception { Thread.sleep(60000); }
            }
        """.trimIndent())
        val buildFile = File(fixture, "build.gradle")
        buildFile.writeText(buildFile.readText().replace("assert timeout.get() == java.time.Duration.ofMinutes(10)",
            "assert timeout.get() == java.time.Duration.ofSeconds(10)") +
            "\ntasks.test.timeout.set(java.time.Duration.ofSeconds(10))\n")
        assertTrue(runGradle(fixture, log, init) != 0, log.readText())
        assertTrue(log.readText().contains("ProgressTest > blocks STARTED"), log.readText())
        assertTrue(log.readText().contains("timeout", ignoreCase = true), log.readText())
    }

    private fun runGradle(fixture: File, log: File, init: File): Int {
        val command = listOf(
            File(System.getProperty("vivenotes.test.gradleHome"), "bin/gradle").path,
            "test", "--offline", "--console=plain", "--no-configuration-cache", "--max-workers=1",
            "--warning-mode=fail", "--init-script", init.path, "--gradle-user-home", System.getProperty("vivenotes.test.gradleUserHome"),
        )
        val process = ProcessBuilder(command).directory(fixture).redirectErrorStream(true).redirectOutput(log)
            .apply { environment()["JAVA_HOME"] = System.getProperty("java.home") }.start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw AssertionError("CI diagnostics fixture timed out:\n${log.readText()}")
        }
        return process.exitValue()
    }
}
