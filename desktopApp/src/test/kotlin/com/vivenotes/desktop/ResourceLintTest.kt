package com.vivenotes.desktop

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResourceLintTest {
    private val project = File(System.getProperty("vivenotes.test.projectRoot"))
    private val linter = File(project, "tools/lint/ResourceLint.java")

    private fun lint(
        defaults: String,
        source: String = "",
        translation: String? = null,
        sourcePath: String = "shared/src/commonMain/kotlin/com/vivenotes/ui/Example.kt",
    ): Pair<Int, String> {
        val fixture = Files.createTempDirectory("vive-resource-lint-").toFile()
        fun write(path: String, text: String) {
            File(fixture, path).apply { parentFile.mkdirs(); writeText(text) }
        }
        try {
            write("shared/src/commonMain/composeResources/values/strings.xml", defaults)
            write(sourcePath, source)
            translation?.let { write("shared/src/commonMain/composeResources/values-fr/strings.xml", it) }
            val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").absolutePath,
                linter.absolutePath, fixture.absolutePath).redirectErrorStream(true).start()
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "Resource lint timed out")
            return process.exitValue() to process.inputStream.bufferedReader().readText()
        } finally {
            fixture.deleteRecursively()
        }
    }

    @Test
    fun acceptsPartialTranslationsReorderedPlaceholdersAndTechnicalIdentifiers() {
        val (status, output) = lint(
            """<resources><string name="greeting">Hello %1${'$'}s, %2${'$'}s</string><string name="close">Close</string></resources>""",
            """
                // Text("This comment is not UI")
                /* Nested /* "comment" */ ignored. */
                object ExampleTags { const val Field = "Size" }
                val id = "example-item"
                toolkit.createCustomCursor(image, point,
                    "Canvas auto-scroll North")
                Text(Strings.close)
                log.event("fixture") { "A diagnostic message" }
            """.trimIndent(),
            """<resources><string name="greeting">%2${'$'}s, bonjour %1${'$'}s</string></resources>""",
        )
        assertEquals(0, status, output)
        assertTrue(output.contains("Resource lint passed"), output)
    }

    @Test
    fun rejectsHardcodedTextAndAccessibilityDescriptionsIncludingTemplates() {
        val (status, output) = lint("<resources><string name=\"close\">Close</string></resources>",
            """
                Text("hello")
                Text("OK")
                val label = "Untranslated choice"
                Modifier.semantics { contentDescription = "Button description" }
                Text("Hello ${'$'}{name.ifBlank { "friend" }}")
            """.trimIndent())
        assertEquals(1, status)
        assertTrue(output.contains("Hardcoded UI text: hello"), output)
        assertTrue(output.contains("Hardcoded UI text: OK"), output)
        assertTrue(output.contains("Untranslated choice"), output)
        assertTrue(output.contains("Button description"), output)
        assertTrue(output.contains("Hardcoded UI text: Hello"), output)
    }

    @Test
    fun acceptsJvmPropertyKeysButStillChecksTheirDefaultsAndOtherCopies() {
        val defaults = "<resources><string name=\"close\">Close</string></resources>"
        val key = "vivenotes.ink.viewportRendering"
        val (status, output) = lint(defaults, """val mode = System.getProperty("$key")""")
        assertEquals(0, status, output)

        val (rejected, problems) = lint(defaults, """
            val mode = System.getProperty("vivenotes.ink.other", "Visible fallback")
            Text("$key")
            val copy = "$key"
        """.trimIndent())
        assertEquals(1, rejected)
        assertTrue(problems.contains("Hardcoded UI text: Visible fallback"), problems)
        assertTrue(problems.contains("Example.kt:2: Hardcoded UI text: $key"), problems)
        assertTrue(problems.contains("Example.kt:3: Hardcoded UI text: $key"), problems)
        assertTrue(problems.contains("Resource lint failed: 3 problem(s)."), problems)
    }

    @Test
    fun rejectsNonWavyLoadingIndicatorsIncludingAliasedAndQualifiedUses() {
        val (status, output) = lint("<resources><string name=\"close\">Close</string></resources>",
            """
                import androidx.compose.material.CircularProgressIndicator as Spinner
                import androidx.compose.material3.LinearProgressIndicator as Bar
                fun content() {
                    androidx.compose.material3.LoadingIndicator()
                    androidx.compose.material3.ContainedLoadingIndicator()
                }
            """.trimIndent())
        assertEquals(1, status, output)
        for (indicator in listOf("CircularProgressIndicator", "LinearProgressIndicator", "LoadingIndicator", "ContainedLoadingIndicator")) {
            assertTrue(output.contains("Non-wavy loading indicator $indicator"), output)
        }
        assertTrue(output.contains("CircularWavyProgressIndicator"), output)
        assertTrue(output.contains("LinearWavyProgressIndicator"), output)
    }

    @Test
    fun onlyTheFirstLaunchBadgeMayUseTheContainedLoadingIndicator() {
        val defaults = "<resources><string name=\"close\">Close</string></resources>"
        val badge = "shared/src/commonMain/kotlin/com/vivenotes/ui/shell/FirstLaunchBadge.kt"
        val contained = """
            import androidx.compose.material3.ContainedLoadingIndicator
            fun content() { ContainedLoadingIndicator() }
        """.trimIndent()
        val (allowed, output) = lint(defaults, contained, sourcePath = badge)
        assertEquals(0, allowed, output)

        val (elsewhere, problems) = lint(defaults, contained,
            sourcePath = "shared/src/commonMain/kotlin/com/vivenotes/ui/shell/TopNavigation.kt")
        assertEquals(1, elsewhere, problems)
        assertTrue(problems.contains("Non-wavy loading indicator ContainedLoadingIndicator"), problems)

        // The badge's exemption is for the one indicator the user asked for, not the uncontained one.
        val (morphing, rejected) = lint(defaults, "fun content() { androidx.compose.material3.LoadingIndicator() }",
            sourcePath = badge)
        assertEquals(1, morphing, rejected)
        assertTrue(rejected.contains("Non-wavy loading indicator LoadingIndicator"), rejected)
    }

    @Test
    fun acceptsWavyIndicatorsAndIgnoresOldNamesInCommentsAndDiagnosticStrings() {
        val (status, output) = lint("<resources><string name=\"close\">Close</string></resources>",
            """
                import androidx.compose.material3.CircularWavyProgressIndicator
                import androidx.compose.material3.LinearWavyProgressIndicator
                // CircularProgressIndicator()
                /* LoadingIndicator() and ContainedLoadingIndicator() */
                fun content() {
                    CircularWavyProgressIndicator()
                    LinearWavyProgressIndicator(progress = { 0.5f })
                    LinearWavyProgressIndicator()
                    log.event("fixture") { "LinearProgressIndicator" }
                }
            """.trimIndent())
        assertEquals(0, status, output)
    }

    @Test
    fun rejectsReferencesWithoutResourcesButIgnoresReferencesInComments() {
        val (status, output) = lint("<resources><string name=\"close\">Close</string></resources>",
            "Text(Strings.missing)\nText(\"\${Strings.missing_template}\")\n// Text(Strings.ignored)")
        assertEquals(1, status)
        assertTrue(output.contains("Missing resource missing"), output)
        assertTrue(output.contains("Missing resource missing_template"), output)
        assertTrue(!output.contains("Missing resource ignored"), output)
    }

    @Test
    fun rejectsLostPlaceholderPositionsAndUnknownTranslatedKeys() {
        val (status, output) = lint(
            """<resources><string name="value">%1${'$'}s and %2${'$'}s</string></resources>""",
            translation = """<resources><string name="value">%1${'$'}s</string><string name="unknown">Unknown</string></resources>""",
        )
        assertEquals(1, status)
        assertTrue(output.contains("Placeholder or resource-type mismatch for value"), output)
        assertTrue(output.contains("Unknown translation key unknown"), output)
    }

    @Test
    fun rejectsDuplicatesUnnumberedFormattingAndInvalidPlurals() {
        val (status, output) = lint("""
            <resources>
                <string name="close">Close</string>
                <string name="close">Another close</string>
                <string name="unnumbered">Hello %s</string>
                <plurals name="pages"><item quantity="one">One page</item></plurals>
            </resources>
        """.trimIndent())
        assertEquals(1, status)
        assertTrue(output.contains("Duplicate resource close"), output)
        assertTrue(output.contains("Use numbered %1${'$'}s or %1${'$'}d"), output)
        assertTrue(output.contains("needs an other quantity"), output)
    }
}
