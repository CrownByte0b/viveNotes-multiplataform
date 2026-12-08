package com.vivenotes.ui.canvas

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vivenotes.data.VideoThumbnailSource
import com.vivenotes.model.Block
import com.vivenotes.model.Mark
import com.vivenotes.model.Run
import com.vivenotes.richtext.RichTextBuffer
import com.vivenotes.ui.theme.ViveNotesTheme
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TextBoxPreviewsTest {
    @Test
    fun linkedTextIsBlueUnderlinedAndHasAnOpenLinkIconBesideIt() = runDesktopComposeUiTest {
        val url = "https://example.com"
        val buffer = RichTextBuffer(listOf(Block(id = "link", runs = listOf(
            Run("Review", setOf(Mark.Link(url))), Run(" later"),
        ))))
        var opened: String? = null
        var edits = 0
        var rendered: AnnotatedString? = null
        setContent {
            val source = buffer.asAnnotatedString(RichTextColors(Color.Green, Color.Blue, Color.Gray))
            rendered = source
            TextBoxPreviews(source, TextStyle(fontSize = 15.sp), Color.Black, 300f,
                thumbnails = null, onEdit = { edits++ }, onOpenVideo = {},
                links = buffer.linkSpans(), linkColor = Color.Blue, onOpenLink = { opened = it })
        }
        val linkStyle = rendered!!.spanStyles.first { it.start == 0 && it.end == 6 }.item
        assertEquals(Color.Blue, linkStyle.color)
        assertEquals(TextDecoration.Underline, linkStyle.textDecoration)
        onNodeWithTag("link-icon-0", useUnmergedTree = true).assertIsDisplayed().performClick()
        assertEquals(url, opened)
        assertEquals(0, edits)
        opened = null
        onRoot().performKeyInput { keyDown(Key.CtrlLeft) }
        onNodeWithTag("text-box-preview").performMouseInput { click(Offset(3f, 7f)) }
        onRoot().performKeyInput { keyUp(Key.CtrlLeft) }
        assertEquals(url, opened)
        assertEquals(0, edits)
        onNodeWithTag("text-box-preview").performTouchInput { click(Offset(3f, 7f)) }
        assertEquals(1, edits)
        assertEquals("Review later", buffer.text)
    }

    @Test
    fun latexPreviewIsVisibleAndOpensItsSourceForEditing() = runDesktopComposeUiTest {
        var edits = 0
        val source = AnnotatedString("Area is \\(\\frac{a}{b}\\).")
        setContent {
            TextBoxPreviews(source, TextStyle(fontSize = 15.sp), Color.Black, 300f,
                thumbnails = null, onEdit = { edits++ }, onOpenVideo = {})
        }
        onNodeWithTag("text-box-preview").assertIsDisplayed().performClick()
        assertEquals(1, edits)
        assertEquals("Area is \\(\\frac{a}{b}\\).", source.text)
    }

    /**
     * A lone `$…$` is text, as on Android since `9f707e0`: prices and shell variables pair up too
     * easily to be read as math. `$$…$$`, `\(…\)` and `\[…\]` still render.
     */
    @Test
    fun singleDollarsStayTextWhileTheOtherDelimitersRender() = runDesktopComposeUiTest {
        val shown = mutableMapOf<String, Boolean>()
        val sources = listOf("Area is \$x^2\$ here.", "It costs \$5 and \$7 today.", "Area is \\(x^2\\) here.",
            "Area is \$\$x^2\$\$ here.", "Area is \\[x^2\\] here.")
        setContent {
            Column {
                sources.forEach { source ->
                    shown[source] = TextBoxPreviews(AnnotatedString(source), TextStyle(fontSize = 15.sp), Color.Black, 300f,
                        thumbnails = null, onEdit = {}, onOpenVideo = {})
                }
            }
        }
        waitForIdle()
        assertEquals(listOf(false, false, true, true, true), sources.map { shown[it] })
    }

    @Test
    fun pressingThePreviewToEditLeavesItsPixelsUntinted() = runDesktopComposeUiTest {
        var edits = 0
        setContent {
            ViveNotesTheme {
                Column {
                    TextBoxPreviews(AnnotatedString("Area is \\(x^2\\) by now."), TextStyle(fontSize = 15.sp),
                        Color.Black, 300f, thumbnails = null, onEdit = { edits++ }, onOpenVideo = {})
                    Box(Modifier.size(80.dp).background(Color.White).testTag("ripple-control").clickable {})
                }
            }
        }
        // The theme's ripple shows on an ordinary clickable, so the probe can see one.
        for ((tag, tinted) in listOf("text-box-preview" to false, "ripple-control" to true)) {
            val node = onNodeWithTag(tag)
            val idle = node.captureToImage().toPixelMap()
            node.performMouseInput { moveTo(Offset(3f, 7f)); press() }
            val pressed = node.captureToImage().toPixelMap()
            node.performMouseInput { release(); moveTo(Offset(-200f, -100f)) }
            assertEquals(tinted, !idle.buffer.contentEquals(pressed.buffer), tag)
        }
        assertEquals(1, edits)
    }

    @Test
    fun multilineDisplayEquationUsesOnePreview() = runDesktopComposeUiTest {
        setContent {
            TextBoxPreviews(AnnotatedString("Before\n\$\$\nx^2\n\$\$\nAfter"),
                TextStyle(fontSize = 15.sp), Color.Black, 300f,
                thumbnails = null, onEdit = {}, onOpenVideo = {})
        }
        onNodeWithTag("text-box-preview").assertIsDisplayed()
    }

    @Test
    fun previewDoesNotCrossStyledParagraphBoundaries() = runDesktopComposeUiTest {
        val buffer = RichTextBuffer(listOf(
            Block.of("Before"), Block.of("\$\$"), Block.of("x^2"),
            Block.of("\$\$"), Block.of("After"),
        ))
        setContent {
            TextBoxPreviews(buffer.asAnnotatedString(RichTextColors(Color.Green, Color.Blue, Color.Gray)),
                TextStyle(fontSize = 15.sp), Color.Black, 300f,
                thumbnails = null, onEdit = {}, onOpenVideo = {})
        }
        onNodeWithTag("text-box-preview").assertIsDisplayed()
    }

    @Test
    fun leadingDisplayFormulaFollowedByEmptyBlockDoesNotCrashLayout() = runDesktopComposeUiTest {
        val buffer = RichTextBuffer(listOf(Block.of("\$\$123456789\$\$ "), Block.of("")))
        setContent {
            TextBoxPreviews(buffer.asAnnotatedString(RichTextColors(Color.Green, Color.Blue, Color.Gray)),
                TextStyle(fontSize = 15.sp), Color.Black, 300f,
                thumbnails = null, onEdit = {}, onOpenVideo = {})
        }
        onNodeWithTag("text-box-preview").assertIsDisplayed()
    }

    @Test
    fun aPlaceholderNeverOverlapsAnyParagraphStyleBoundary() = runDesktopComposeUiTest {
        val text = "A \\(x^2\\) Z"
        setContent {
            Column {
                (1 until text.length).forEach { boundary ->
                    val annotated = AnnotatedString(text, paragraphStyles = listOf(
                        AnnotatedString.Range(ParagraphStyle(textAlign = TextAlign.Start), 0, boundary),
                        AnnotatedString.Range(ParagraphStyle(textAlign = TextAlign.End), boundary, text.length),
                    ))
                    TextBoxPreviews(annotated, TextStyle(fontSize = 15.sp), Color.Black, 300f,
                        thumbnails = null, onEdit = {}, onOpenVideo = {})
                }
                (0..text.length).forEach { boundary ->
                    val annotated = AnnotatedString(text, paragraphStyles = listOf(
                        AnnotatedString.Range(ParagraphStyle(textAlign = TextAlign.Center),
                            boundary, boundary),
                    ))
                    TextBoxPreviews(annotated, TextStyle(fontSize = 15.sp), Color.Black, 300f,
                        thumbnails = null, onEdit = {}, onOpenVideo = {})
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun storedAndroidEquationMarkRendersInAReadOnlyTextBox() = runDesktopComposeUiTest {
        setContent {
            TextBoxPreviews(AnnotatedString("Value \uFFFC"), TextStyle(fontSize = 15.sp),
                Color.Black, 300f, thumbnails = null, onEdit = {}, onOpenVideo = {},
                storedEquations = listOf(EquationPreview(6, 7, "\\frac{1}{2}")))
        }
        onNodeWithTag("text-box-preview").assertIsDisplayed()
    }

    @Test
    fun loadedYouTubeCardOpensTheOriginalTimedUrl() = runDesktopComposeUiTest {
        val id = "dQw4w9WgXcQ"
        val url = "https://youtu.be/$id?t=90"
        val png = ByteArrayOutputStream().also { stream ->
            ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", stream)
        }.toByteArray()
        assertEquals(2, png.decodeToImageBitmap().width)
        // The thumbnail loads on Dispatchers.Default, which waitForIdle does not track; a slow
        // source keeps the test on that path, as a loaded CI runner is.
        val loads = AtomicInteger()
        val source = object : VideoThumbnailSource {
            override suspend fun load(videoId: String): ByteArray? {
                delay(300)
                loads.incrementAndGet()
                return png.takeIf { videoId == id }
            }
        }
        var opened: String? = null
        var edits = 0
        setContent {
            TextBoxPreviews(AnnotatedString("Watch $url later"), TextStyle(fontSize = 15.sp),
                Color.Black, 340f, source, onEdit = { edits++ }, onOpenVideo = { opened = it })
        }
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithTag("video-preview-$id", useUnmergedTree = true).assertIsDisplayed(); true }.getOrDefault(false)
        }
        assertEquals(1, loads.get())
        onNodeWithTag("video-play-$id", useUnmergedTree = true).performClick()
        assertEquals(url, opened)
        onNodeWithTag("video-preview-$id", useUnmergedTree = true)
            .performTouchInput { click(Offset(8f, 8f)) }
        assertEquals(1, edits)
        assertTrue(url.contains("t=90"))
    }
}
