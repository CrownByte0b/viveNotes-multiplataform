package com.vivenotes.desktop

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OneNoteBuildConfigurationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun aPrebuiltLibraryAndItsLicenseArePackagedWithoutAParserCheckoutAndRefreshWithConfigurationCache() {
        val project = File(System.getProperty("vivenotes.test.projectRoot"))
        val fixture = temp.newFolder("app")
        // onenote_parser now comes from crates.io, so no onenote.rs checkout sits beside the converter.
        val converter = File(fixture, "converter/vive-converter").apply { mkdirs() }
        File(converter, "Cargo.toml").writeText("[package]\nname = \"fixture\"\n")
        File(converter, "LICENSE").writeText("converter license")
        val library = File(fixture, "prebuilt").apply { writeText("native library") }
        File(project, "gradle/onenote-converter.gradle.kts").copyTo(File(fixture, "converter.gradle.kts"))
        File(fixture, "settings.gradle.kts").writeText("rootProject.name = \"onenote-package-test\"\n")
        File(fixture, "build.gradle.kts").writeText("""
            tasks.register<ProcessResources>("jvmProcessResources") {
                destinationDir = layout.buildDirectory.dir("resources").get().asFile
            }
            apply(from = "converter.gradle.kts")
        """.trimIndent())

        runGradle(fixture)
        val resources = File(fixture, "build/resources/onenote")
        val libraries = File(resources, "native").walkTopDown().filter { it.isFile }.toList()
        assertEquals(1, libraries.size)
        assertEquals("native library", libraries.single().readText())
        assertEquals("converter license", File(resources, "licenses/LICENSE-vive-converter.txt").readText())
        assertEquals(listOf("LICENSE-vive-converter.txt"), File(resources, "licenses").list()?.sorted())

        library.writeText("updated native library")
        File(converter, "LICENSE").writeText("updated converter license")
        runGradle(fixture)
        assertEquals("updated native library", libraries.single().readText())
        assertEquals("updated converter license", File(resources, "licenses/LICENSE-vive-converter.txt").readText())
        assertTrue(File(fixture, "gradle.log").readText().contains("Reusing configuration cache"))
    }

    @Test
    fun theBundledNoticeTellsUsersTheParserLicenseAndWhereItsSourceIs() {
        val project = File(System.getProperty("vivenotes.test.projectRoot"))
        val notice = File(project, "shared/src/jvmMain/resources/onenote/NOTICE").readText()
        assertContains(notice, "onenote_parser")
        assertContains(notice, "Mozilla Public License 2.0")
        assertContains(notice, "https://github.com/msiemens/onenote.rs")
        assertContains(notice, "https://crates.io/crates/onenote_parser")
    }

    @Test
    fun theBundledNoticeTellsUsersTheConverterLicenseAndWhereItsSourceIs() {
        // vive-converter v1.1.2 ships MPL-2.0 text in its LICENSE, matching its Cargo.toml.
        val project = File(System.getProperty("vivenotes.test.projectRoot"))
        val notice = File(project, "shared/src/jvmMain/resources/onenote/NOTICE").readText()
        assertContains(notice, "vive-converter is licensed under the Mozilla Public License 2.0")
        assertContains(notice, "https://github.com/CrownByte0b/vive-converter")
        assertTrue("AquilaIgnis" !in notice, "the converter's repository moved to CrownByte0b")
    }

    private fun runGradle(fixture: File) {
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val gradle = File(System.getProperty("vivenotes.test.gradleHome"), "bin/gradle${if (windows) ".bat" else ""}")
        val command = (if (windows) listOf("cmd", "/c", gradle.path) else listOf(gradle.path)) + listOf(
            "jvmProcessResources", "-PviveConverterDir=converter/vive-converter", "-PviveConverterLibrary=prebuilt",
            "--offline", "--console=plain", "--configuration-cache", "--gradle-user-home",
            System.getProperty("vivenotes.test.gradleUserHome"),
        )
        val log = File(fixture, "gradle.log")
        val process = ProcessBuilder(command).directory(fixture).redirectErrorStream(true).redirectOutput(log).apply {
            environment()["JAVA_HOME"] = System.getProperty("java.home")
        }.start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw AssertionError("OneNote packaging probe timed out:\n${log.readText()}")
        }
        assertEquals(0, process.exitValue(), log.readText())
    }
}
