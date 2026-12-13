package com.vivenotes.spelling

import com.vivenotes.ai.InkWord
import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Android's instrumented HandwritingSpellingTest, on this device's settings and dictionary files. */
class HandwritingSpellingTest {
    @get:Rule val folder = TemporaryFolder()

    private val settings get() = File(folder.root, "config/spelling.properties")
    private val personal get() = File(folder.root, "data/${HandwritingSpelling.PERSONAL_WORDS}")

    @Test fun bundledDictionaryRecognizesAndRanksHandwritingOffTheHeap() {
        val started = System.nanoTime()
        val graph = wordGraphResource(ENGLISH_WORDS_RESOURCE)
        val dictionary = EnglishSpellingDictionary(graph)
        val loaded = System.nanoTime()
        // A direct buffer, as Android maps its uncompressed asset: the list is not on the Java heap.
        assertTrue(graph.outsideHeap)
        val examples = mapOf(
            "recieve" to "receive", "speling" to "spelling", "misspeled" to "misspelled",
            "seperete" to "separate", "freind" to "friend", "becuase" to "because",
            "necesary" to "necessary", "addres" to "address", "writng" to "writing", "tomorow" to "tomorrow",
        )
        for ((typo, intended) in examples) {
            assertFalse(typo, dictionary.knows(typo))
            assertTrue(intended, dictionary.knows(intended))
            val suggestions = dictionary.suggestions(typo)
            assertTrue("$typo -> $suggestions", intended in suggestions)
            assertTrue(suggestions.size <= 3)
        }
        for (word in listOf("London", "Alice’s", "couldn't", "Couldn’t", "reconsidered", "notebooks", "organizing")) {
            assertTrue(word, dictionary.knows(word))
        }
        assertTrue("Receive" in dictionary.suggestions("Recieve"))
        val pageOfWords = examples.flatMap { (typo, intended) -> listOf(typo, intended, intended.uppercase()) }
        val checked = System.nanoTime()
        repeat(1000) { pageOfWords.forEach(dictionary::knows) }
        val looked = System.nanoTime()
        println("Dictionary load %.2f ms; %d lookups %.1f ms".format((loaded - started) / 1e6,
            1000 * pageOfWords.size, (looked - checked) / 1e6))
    }

    @Test fun offlineDictionaryAndBothDismissalsSurviveReopening() {
        val first = InkWord("recieve", 0f, 0f, 60f, 18f, listOf("one"), true)
        val second = first.copy(strokeIds = listOf("two"))
        val words = listOf(first, second, first.copy(text = "receive"))
        val issue = SpellingIssue("page", first)
        val service = HandwritingSpelling(settings, personal, defaultEnabled = true)
        assertEquals(listOf(first, second), service.Page("page").misspellings(words))
        assertTrue("receive" in service.suggestions("recieve"))
        service.dismiss(issue, all = false)
        // The ignored occurrence is this ink on this page only.
        assertEquals(listOf(second), service.Page("page").misspellings(words))
        val reopened = HandwritingSpelling(settings, personal, defaultEnabled = true)
        assertEquals(listOf(second), reopened.Page("page").misspellings(words))
        assertEquals(listOf(first, second), reopened.Page("other page").misspellings(words))
        reopened.dismiss(issue.copy(word = second), all = true)
        assertTrue(personal.isFile)
        assertEquals(listOf("recieve"), reopened.personalWords())
        assertTrue(HandwritingSpelling(settings, personal, defaultEnabled = true).Page("other page").misspellings(words).isEmpty())
        // Taken out again, the word is flagged again.
        reopened.removePersonalWords(listOf("Recieve"))
        assertEquals(listOf(first, second), HandwritingSpelling(settings, personal, defaultEnabled = true)
            .Page("other page").misspellings(words))
    }

    @Test fun eachChangeBumpsTheRevision() {
        val service = HandwritingSpelling(settings, personal, defaultEnabled = true)
        val issue = SpellingIssue("page", InkWord("recieve", 0f, 0f, 60f, 18f, listOf("one"), true))
        service.dismiss(issue, all = false)
        service.addPersonalWords(listOf("zettel"))
        service.removePersonalWords(listOf("zettel"))
        assertEquals(3L, service.revision.value)
    }

    @Test fun checkingIsOnByDefaultOnlyWhenTheAppRunsInEnglish() {
        val original = Locale.getDefault()
        fun inLanguage(locale: Locale): HandwritingSpelling {
            Locale.setDefault(locale)
            return HandwritingSpelling(settings, personal, com.vivenotes.diagnostics.DebugLog())
        }
        try {
            assertTrue(inLanguage(Locale.US).enabled.value)
            assertTrue(inLanguage(Locale.UK).enabled.value)
            assertFalse(inLanguage(Locale.GERMANY).enabled.value)
            assertFalse(inLanguage(Locale.JAPAN).enabled.value)
            // Once the writer chooses, the choice holds in any language.
            inLanguage(Locale.US).setEnabled(false)
            assertFalse(inLanguage(Locale.US).enabled.value)
            inLanguage(Locale.GERMANY).setEnabled(true)
            assertTrue(inLanguage(Locale.GERMANY).enabled.value)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun anUnreadableSettingsFileReadsAsDefaults() {
        settings.parentFile.mkdirs()
        settings.writeBytes(byteArrayOf(0x5c, 0x75, 0x30)) // A broken \u escape.
        val service = HandwritingSpelling(settings, personal, defaultEnabled = true)
        assertTrue(service.enabled.value)
        service.setEnabled(false)
        assertFalse(HandwritingSpelling(settings, personal, defaultEnabled = true).enabled.value)
        assertFalse(File(settings.path + ".new").exists())
    }
}
