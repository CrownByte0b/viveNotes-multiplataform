package com.vivenotes.desktop

import com.vivenotes.desktop.update.INSTALLER_NAME
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsPackagingTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun stagesVerifiedWindowsHelperAndNoticesAndRejectsTampering() {
        // This offline Gradle fixture uses the Unix launcher. The real MSI lifecycle runs in
        // windows-msi.yml on Windows, where an installer can actually be executed.
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"))
        val fixture = buildFixture()
        val archive = File(fixture, "uv.zip")
        zip(archive, mapOf("uv.exe" to "fake Windows helper", "unwanted.exe" to "not shipped"))
        val jar = File(fixture, "dependency.jar")
        zip(jar, mapOf("META-INF/LICENSE.txt" to "library license", "META-INF/NOTICE" to "notice",
            "../../NOTICE" to "escape", "com/example/Code.class" to "not a notice"))
        val license = File(fixture, "LICENSE.md").apply { writeText("app license") }
        val init = File(fixture, "probe.gradle").apply {
            writeText("""
                gradle.projectsEvaluated {
                    def p = gradle.rootProject.project(':desktopApp')
                    def dist = p.extensions.getByName('compose').desktop.application.nativeDistributions
                    assert dist.packageName == 'Vive Notes'
                    assert p.version.toString() == '1.0.2-dev.0'
                    assert dist.packageVersion == '1.0.2'
                    assert dist.includeAllModules
                    assert dist.targetFormats.collect { it.toString() }.contains('Msi')
                    assert dist.windows.perUserInstall
                    assert dist.windows.menu && dist.windows.shortcut && dist.windows.dirChooser
                    assert dist.windows.upgradeUuid == '6d1f580e-dc54-4d47-bc21-c84aef8f8011'
                    assert !p.extensions.getByName('compose').desktop.application.buildTypes.release.proguard.isEnabled().get()
                    p.tasks.named('prepareWindowsResources').configure {
                        uvUrl.set(gradle.rootProject.file('uv.zip').toURI().toString())
                        uvSha256.set('${sha256(archive)}')
                        jars.setFrom(gradle.rootProject.file('dependency.jar'))
                        notices.setFrom(gradle.rootProject.file('LICENSE.md'))
                    }
                }
            """.trimIndent())
        }
        assertEquals(0, runGradle(fixture, init), File(fixture, "probe.log").readText())
        val resources = File(fixture, "desktopApp/build/windows/resources/windows-x64")
        assertEquals("fake Windows helper", File(resources, "bin/uv.exe").readText())
        assertFalse(File(resources, "bin/unwanted.exe").exists())
        assertEquals(license.readText(), File(resources, "licenses/LICENSE.md").readText())
        val digest = sha256(jar)
        fun noticePath(entry: String) = File(resources,
            "licenses/dependencies/${digest.take(16)}/${sha256(entry.toByteArray()).take(16)}.txt")
        assertEquals("library license",
            noticePath("META-INF/LICENSE.txt").readText())
        assertEquals("notice",
            noticePath("META-INF/NOTICE").readText())
        assertTrue(File(resources, "licenses/NOTICES.tsv").readText().contains("$digest\tdependency.jar\tMETA-INF/LICENSE.txt"))
        assertTrue(resources.walkTopDown().filter { it.isFile }.all {
            it.relativeTo(resources).invariantSeparatorsPath.length <= 80
        }, "WiX source paths must leave room for the checkout and app image directories")
        assertEquals("$digest  dependency.jar\n", File(resources, "licenses/SHA256SUMS").readText())
        assertFalse(File(resources, "licenses/NOTICE").exists())
        assertFalse(resources.walkTopDown().any { it.name == "Code.class" })

        archive.appendText("tampered")
        assertTrue(runGradle(fixture, init) != 0)
        assertTrue(File(fixture, "probe.log").readText().contains("SHA-256 mismatch"))
        assertFalse(File(resources, "bin/uv.exe").exists(), "A failed verification must not leave an old helper")
    }

    @Test
    fun windowsIconContainsStandardSizesAndWorkflowRunsInstalledSmoke() {
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val icon = File(root, "packaging/windows/ViveNotes.ico").readBytes()
        assertEquals(listOf(0, 0, 1, 0), icon.take(4).map { it.toInt() })
        val count = (icon[4].toInt() and 255) or ((icon[5].toInt() and 255) shl 8)
        val sizes = (0 until count).map { icon[6 + it * 16].toInt() and 255 }.toSet()
        assertTrue(sizes.containsAll(setOf(0, 16, 32, 48, 64, 128)))
        val workflow = File(root, ".github/workflows/windows-msi.yml").readText()
        assertTrue(workflow.contains("runs-on: windows-2025"))
        assertTrue(workflow.contains("./packaging/windows/build.ps1"))
        assertTrue(workflow.contains("./packaging/windows/smoke-test.ps1"))
        assertTrue(workflow.contains("./packaging/windows/prepare-test-desktop.ps1"))
        assertTrue(File(root, ".github/workflows/desktop-tests.yml").readText()
            .contains("./packaging/windows/prepare-test-desktop.ps1"))
    }

    @Test
    fun versionTagsStoreTheTestedInstallerAndChecksumForManualReleaseDrafts() {
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val workflow = File(root, ".github/workflows/windows-msi.yml").readText()
        assertTrue(workflow.contains("tags: ['v*']"))
        assertTrue(workflow.contains("    permissions:\n      contents: read\n"))
        assertFalse(workflow.contains("contents: write"), "Tag builds cannot publish releases")
        assertFalse(workflow.contains("gh release create"))
        assertTrue(workflow.contains("name: ViveNotes-Windows-x64"))
        assertTrue(workflow.contains("desktopApp/build/windows/*.msi"))
        assertTrue(workflow.contains("desktopApp/build/windows/*.sha256"))
        val build = File(root, "packaging/windows/build.ps1").readText()
        assertEquals("ViveNotes-x64.msi", INSTALLER_NAME)
        assertTrue(build.contains("Join-Path \$output.FullName \"$INSTALLER_NAME\""),
            "The updater looks for build.ps1's installer name, the same for every version")
        val attach = File(root, ".github/scripts/attach_release_artifacts.py").readText()
        assertTrue(attach.contains("\nMSI = \"$INSTALLER_NAME\"\n"), "The release carries the name the updater asks for")
        assertTrue(build.contains("\"\$msi.sha256\""))
    }

    @Test
    fun developmentVersionsBuildANumericInstallerWhileExplicitVersionsStayStrict() {
        // build.ps1 refuses to run elsewhere. Gradle is faked: this checks the script's version
        // handling, and windows-msi.yml goes on to build and install a real MSI.
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val fixture = temp.newFolder("msi")
        val script = File(root, "packaging/windows/build.ps1")
            .copyTo(File(fixture, "packaging/windows/build.ps1"))
        File(fixture, "gradlew.bat").writeText("""
            @echo off
            echo %*>gradle-arguments.txt
            mkdir "desktopApp\build\compose\binaries\main-release\msi" 2>nul
            echo installer>"desktopApp\build\compose\binaries\main-release\msi\Vive Notes-1.0.2.msi"
        """.trimIndent().replace("\n", "\r\n"))
        val wix = File(fixture, "wix").apply { File(this, "bin").mkdirs() }
        for (tool in listOf("candle.exe", "light.exe")) {
            File(System.getenv("SystemRoot"), "System32/cmd.exe").copyTo(File(wix, "bin/$tool"))
        }
        val output = File(fixture, "build.log")
        fun build(vararg arguments: String): Int {
            val process = ProcessBuilder(listOf("pwsh", "-NoProfile", "-File", script.path) + arguments)
                .directory(fixture).redirectErrorStream(true).redirectOutput(output)
                .apply { environment()["WIX"] = wix.path }.start()
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw AssertionError("build.ps1 timed out:\n${output.readText()}")
            }
            return process.exitValue()
        }

        val installers = File(fixture, "desktopApp/build/windows")
        // As nativePackageVersion: a suffix may follow '-', '+' or '.' (gradle.properties had 1.2.1.dev0).
        for (development in listOf("1.0.2-dev.0", "1.0.2.dev0", "1.0.2+build")) {
            File(fixture, "gradle.properties").writeText("version=$development\n")
            assertEquals(0, build(), output.readText())
            assertTrue(File(fixture, "gradle-arguments.txt").readText().contains("-Pversion=$development "),
                "The app keeps reporting its development version $development")
            assertEquals(listOf(INSTALLER_NAME, "$INSTALLER_NAME.sha256"), installers.list()!!.sorted(), output.readText())
            assertTrue(File(installers, "$INSTALLER_NAME.sha256").readText().endsWith("  $INSTALLER_NAME\r\n"))
        }

        assertEquals(0, build("-Version", "1.0.2"), output.readText())
        assertTrue(File(fixture, "gradle-arguments.txt").readText().contains("-Pversion=1.0.2 "))
        assertEquals(listOf(INSTALLER_NAME, "$INSTALLER_NAME.sha256"), installers.list()!!.sorted(),
            "Every version builds the installer under its one name")

        for (rejected in listOf("1.0.2-dev.0", "1.0.2.dev0", "1.0.2-rc.1", "1.0.2+build")) {
            assertTrue(build("-Version", rejected) != 0, "A release version must be numeric: $rejected")
            assertTrue(output.readText().contains("MSI versions must be"), output.readText())
        }
    }

    /**
     * The installed app's start-up cache (desktop/aot): the build's key hashes the runtime, the jars
     * and the launch options; the main launcher maps the cache, and a second launcher, without
     * shortcuts, records it with exactly the main launcher's options otherwise. Windows itself builds
     * and installs the MSI in windows-msi.yml, whose smoke test launches it twice.
     */
    @Test
    fun theStartUpCacheIsKeyedByTheBuildAndRecordedByASecondLauncherWithTheSameOptions() {
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"))
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        assertEquals("win-shortcut=false\nwin-menu=false\n", File(root, "packaging/windows/vivenotes-aot.properties").readText(),
            "The recording launcher gets no shortcut and the main launcher's options")
        val fixture = buildFixture()
        val runtime = File(fixture, "runtime")
        val runtimeFiles = listOf("bin/server/jvm.dll", "lib/modules", "bin/java.exe")
        runtimeFiles.forEach { File(runtime, it).apply { parentFile.mkdirs(); writeText("runtime $it") } }
        val jars = listOf("b.jar", "a.jar").map { name -> File(fixture, name).apply { writeText("classes of $name") } }
        val options = listOf("--enable-native-access=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt=ALL-UNNAMED")
        // As jpackage writes them on Windows; it gives the added launcher the main one's options.
        val main = """
            [Application]
            app.classpath=${'$'}APPDIR\a.jar;${'$'}APPDIR\b.jar
            app.mainclass=com.vivenotes.desktop.MainKt

            [JavaOptions]
            java-options=-Djpackage.app-version=1.2.5
            java-options=--enable-native-access=ALL-UNNAMED
            java-options=-Dcompose.application.resources.dir=${'$'}APPDIR\resources
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        File(fixture, "main.cfg").writeText(main)
        File(fixture, "other.cfg").writeText(main.replace("MainKt", "OtherKt"))
        File(fixture, "cached.cfg").writeText(main.replace("version=1.2.5", "version=1.2.5\r\njava-options=-XX:AOTCache=old.aot"))
        val init = File(fixture, "probe.gradle").apply {
            writeText("""
                gradle.projectsEvaluated {
                    def p = gradle.rootProject.project(':desktopApp')
                    p.tasks.named('prepareReleaseWindowsAotCache').configure {
                        runtimeImage.set(gradle.rootProject.file('runtime'))
                        jars.setFrom(gradle.rootProject.files('b.jar', 'a.jar'))
                        jvmArgs.set(${options.joinToString(", ", "[", "]") { "'$it'" }})
                        launcherName.set('Vive Notes')
                    }
                    p.tasks.register('probeLauncherConfigurations') {
                        doLast {
                            def setup = p.tasks.named('prepareReleaseWindowsAotCache').get().class
                            while (setup.simpleName != 'PrepareWindowsAotCache') setup = setup.superclass
                            def builder = setup.getField('Companion').get(null)
                            def root = gradle.rootProject.projectDir
                            def text = { new File(root, it).text }
                            def key = 'abababababababababababababababab'
                            def written = builder.launcherConfigurations(text('main.cfg'), text('main.cfg'), 'Vive Notes', key)
                            new File(root, 'main-out.cfg').text = written.first
                            new File(root, 'recorder-out.cfg').text = written.second
                            ['other.cfg', 'cached.cfg'].each { name ->
                                try {
                                    builder.launcherConfigurations(text(name == 'cached.cfg' ? name : 'main.cfg'), text(name), 'Vive Notes', key)
                                    new File(root, name + '.out').text = 'accepted'
                                } catch (IllegalStateException refused) {
                                    new File(root, name + '.out').text = refused.message
                                }
                            }
                        }
                    }
                }
            """.trimIndent())
        }

        assertEquals(0, runGradle(fixture, init, ":desktopApp:prepareReleaseWindowsAotCache", ":desktopApp:probeLauncherConfigurations"),
            File(fixture, "probe.log").readText())

        val identity = runtimeFiles.map { "runtime $it ${sha256("runtime $it".toByteArray())}" } +
            jars.map(::sha256).sorted().map { "jar $it" } + options.map { "option $it" } + "launcher Vive Notes"
        assertEquals(sha256(identity.joinToString("\n").toByteArray()).take(32) + "\n",
            File(fixture, "desktopApp/build/windows/aot-cache/prepareReleaseWindowsAotCache/key").readText())

        val cache = "${'$'}LOCALAPPDATA/ViveNotes/Cache/aot/abababababababababababababababab.aot"
        val application = "[Application]\r\napp.classpath=${'$'}APPDIR\\a.jar;${'$'}APPDIR\\b.jar\r\n" +
            "app.mainclass=com.vivenotes.desktop.MainKt\r\n\r\n[JavaOptions]\r\njava-options=-Djpackage.app-version=1.2.5\r\n" +
            "java-options=--enable-native-access=ALL-UNNAMED\r\njava-options=-Dcompose.application.resources.dir=${'$'}APPDIR\\resources\r\n"
        assertEquals(application + "java-options=-XX:AOTCache=$cache\r\njava-options=-XX:+VerifySharedSpaces\r\n" +
            "java-options=-Dvivenotes.aot.cache=$cache\r\njava-options=-Dvivenotes.aot.recorder=${'$'}ROOTDIR/vivenotes-aot.exe\r\n",
            File(fixture, "main-out.cfg").readText())
        assertEquals(application + "java-options=-XX:AOTCacheOutput=$cache\r\njava-options=-Dvivenotes.aot.recording=$cache\r\n" +
            "java-options=-Dvivenotes.launcher=${'$'}ROOTDIR/Vive Notes.exe\r\n",
            File(fixture, "recorder-out.cfg").readText())
        assertTrue(File(fixture, "other.cfg.out").readText().startsWith("The recording launcher must start the app as the main one does"),
            File(fixture, "other.cfg.out").readText())
        assertTrue(File(fixture, "cached.cfg.out").readText().startsWith("The launchers name a start-up cache already"),
            File(fixture, "cached.cfg.out").readText())
    }

    /** A copy of the build scripts, enough for Gradle to configure the desktop project offline. */
    private fun buildFixture(): File {
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val fixture = temp.newFolder("app")
        for (path in listOf(
            "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradle/libs.versions.toml",
            "shared/build.gradle.kts", "webApp/build.gradle.kts", "desktopApp/build.gradle.kts",
            "gradle/karma/managed-chromium.js", "gradle/karma/ink-engine.js",
            "gradle/browser-test-page.gradle.kts", "gradle/ink-engine.gradle.kts",
            "gradle/onenote-converter.gradle.kts", "gradle/test-display.gradle.kts",
            "gradle/tests/ratex-webpack.cjs", "webApp/webpack.config.d/ratex.js",
            "gradle/tests/dev-server-static.cjs", "webApp/webpack.config.d/dev-server.js",
        )) File(root, path).copyTo(File(fixture, path).apply { parentFile.mkdirs() })
        return fixture
    }

    private fun runGradle(fixture: File, init: File, vararg tasks: String = arrayOf(":desktopApp:prepareWindowsResources")): Int {
        val command = listOf(File(System.getProperty("vivenotes.test.gradleHome"), "bin/gradle").path) + tasks +
            listOf("--rerun-tasks", "--offline", "--console=plain",
            "-Pversion=1.0.2-dev.0", "--no-configuration-cache", "--init-script", init.path, "--gradle-user-home",
            System.getProperty("vivenotes.test.gradleUserHome"))
        val log = File(fixture, "probe.log")
        val process = ProcessBuilder(command).directory(fixture).redirectErrorStream(true).redirectOutput(log)
            .apply { environment()["JAVA_HOME"] = System.getProperty("java.home") }.start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw AssertionError("Windows packaging probe timed out:\n${log.readText()}")
        }
        return process.exitValue()
    }

    private fun zip(file: File, entries: Map<String, String>) = ZipOutputStream(file.outputStream()).use { zip ->
        entries.forEach { (name, text) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
    }

    private fun sha256(file: File): String = sha256(file.readBytes())

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
