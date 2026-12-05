package com.vivenotes.desktop

import com.vivenotes.desktop.update.DesktopUpdates
import com.vivenotes.desktop.update.flatpakBundleName
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlatpakPackagingTest {
    @Test
    fun packagingContracts() {
        assumeTrue(System.getProperty("os.name").startsWith("Linux"))
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val process = ProcessBuilder("python3", "-B", "packaging/flatpak/test_packaging.py")
            .directory(root).redirectErrorStream(true).start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Packaging contracts timed out")
        assertEquals(0, process.exitValue(), process.inputStream.bufferedReader().readText())
    }

    /**
     * The release bundle's launcher turns on the check for newer releases, which looks for the bundle
     * name build.py writes and every release attaches. Flathub's launcher does not: Flathub updates it.
     */
    @Test
    fun theReleaseBundleLooksForNewReleasesAndFlathubDoesNot() {
        val root = File(System.getProperty("vivenotes.test.projectRoot"))
        val option = "-D${DesktopUpdates.UPDATES_PROPERTY}=${DesktopUpdates.GITHUB_RELEASES} \\\n"
        assertTrue(File(root, "packaging/flatpak/vivenotes").readText().contains(option))
        assertTrue(!File(root, "packaging/flathub/vivenotes").readText().contains(DesktopUpdates.UPDATES_PROPERTY))

        val build = File(root, "packaging/flatpak/build.py").readText()
        assertTrue(build.contains("bundle = output / f\"ViveNotes-{version}-{ARCH}.flatpak\""), "build.py names the bundle")
        assertTrue(Regex("""^ARCH = "x86_64"$""", RegexOption.MULTILINE).containsMatchIn(build))
        val attach = File(root, ".github/scripts/attach_release_artifacts.py").readText()
        assertTrue(attach.contains("f\"ViveNotes-{version}-x86_64.flatpak\""), "and so does every release")
        assertEquals("ViveNotes-1.3.0-x86_64.flatpak", flatpakBundleName("1.3.0"))
    }
}
