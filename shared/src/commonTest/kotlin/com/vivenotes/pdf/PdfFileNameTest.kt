package com.vivenotes.pdf

import com.vivenotes.localization.Strings
import kotlin.test.*

/** Runs on JVM, JS and Wasm: Java's `\p{Cntrl}` once made the regex a syntax error in JavaScript. */
class PdfFileNameTest {
    @Test
    fun reservedAndControlCharactersBecomeHyphens() {
        assertEquals("a-b-c-d-e-f-g-h-i-j", "a/b\\c:d*e?f\"g<h>i|j".sanitisedForFileName())
        assertEquals("tab-line-null-del-end", "tab\tline\nnull\u0000del\u007Fend".sanitisedForFileName())
        assertEquals("Café ∑ notes", "  Café ∑ notes  ".sanitisedForFileName())
    }

    @Test
    fun aLongTitleIsCutAndABlankOneIsNamedNotes() {
        assertEquals(80, "x".repeat(200).sanitisedForFileName().length)
        assertEquals(Strings.notes, "   ".sanitisedForFileName())
    }
}
