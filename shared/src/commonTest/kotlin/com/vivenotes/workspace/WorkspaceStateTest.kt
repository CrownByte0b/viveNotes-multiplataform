package com.vivenotes.workspace

import com.vivenotes.data.ImportedPicture
import com.vivenotes.data.InkEdit
import com.vivenotes.model.Block
import com.vivenotes.model.BlockType
import com.vivenotes.model.PageDoc
import com.vivenotes.model.PageStyle
import com.vivenotes.model.PaperSize
import com.vivenotes.model.Run
import com.vivenotes.model.Mark
import com.vivenotes.model.Outline
import com.vivenotes.model.ink.PAGE_BASIC
import com.vivenotes.model.ink.PAGE_SOLID
import com.vivenotes.model.ink.ShapeSegment
import com.vivenotes.model.ink.seedSegments
import com.vivenotes.model.ink.ShapeCandidate
import com.vivenotes.model.ink.ShapeKind
import com.vivenotes.model.ink.LineType
import com.vivenotes.model.ink.InkPage
import com.vivenotes.model.ink.InkSample
import com.vivenotes.model.ink.InkSelection
import com.vivenotes.model.ink.InkSelectionBounds
import com.vivenotes.model.ink.InkSelectionChange
import com.vivenotes.model.ink.VisibleInkStroke
import com.vivenotes.model.ink.ends
import com.vivenotes.model.ink.arms
import com.vivenotes.model.JsonDocumentCodec
import com.vivenotes.localization.Strings
import com.vivenotes.richtext.TextSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertSame

class WorkspaceStateTest {

    @Test
    fun everyAndroidShapeCanBePlacedStyledSerializedAndUndone() {
        ShapeKind.entries.forEach { kind ->
            val settings = ShapeToolSettings(kind = kind, lineType = LineType.Dashed,
                borderWidth = 7, borderArgb = 0xFF3584E4.toInt(), fillArgb = 0xFFE01B24.toInt())
            val initial = WorkspaceState.demo().setShapeSettings(settings).toggleShapeTool()
            val placed = initial.createShape(200f, 300f, 400f, 430f)
            val shape = placed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()
            assertEquals(kind, shape.kind)
            assertTrue(shape.segments.isNotEmpty())
            assertEquals(LineType.Dashed, shape.lineType)
            assertEquals(7f, shape.borderWidth)
            assertEquals(settings.borderArgb, shape.borderArgb)
            assertEquals(if (kind.isCurvePath || kind in setOf(ShapeKind.Line, ShapeKind.Arrow)) null
                else settings.fillArgb, shape.fillArgb)
            assertEquals(shape, JsonDocumentCodec.decode(
                JsonDocumentCodec.encode(placed.selectedPage!!.document)).outlines.last())
            assertEquals(initial.selectedPage!!.document, placed.undoStructure().selectedPage!!.document)
        }
    }

    @Test
    fun shapeToolSelectionAndSelectedStylesFollowPrimeObjectRules() {
        val initial = WorkspaceState.demo().toggleShapeTool()
        assertFalse(initial.textToolArmed)
        assertFalse(initial.objectLassoArmed)
        val placed = initial.createShape(200f, 300f)
        val shape = placed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()
        assertEquals(setOf(shape.id), placed.selectedObjectIds)
        val styled = placed.setSelectedShapeLineType(LineType.Dotted)
            .setSelectedShapeBorderWidth(40).setSelectedShapeFill(0xFF2EC27E.toInt())
        val changed = styled.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()
        assertEquals(LineType.Dotted, changed.lineType)
        assertEquals(12f, changed.borderWidth)
        assertEquals(0xFF2EC27E.toInt(), changed.fillArgb)
        assertEquals(setOf(shape.id), styled.toggleObjectLock().selectedObjectIds)
        assertFalse(styled.selectPointer().shapeToolArmed)
        assertEquals(initial, initial.createShape(200f, 0f))
    }

    @Test
    fun recognizedRectangleIsSelectedStyledAndUndoable() {
        val initial = WorkspaceState.demo().selectInkTool(InkTool.Pen)
        val bodyId = initial.bodyTextOutline!!.id
        val ready = initial.focusBody().copy(selectedTextOutlineIds = setOf(bodyId))
        val pen = InkPenSettings(sizeDp = 6f, colorArgb = 0x33123456.toInt(),
            colorFollowsTheme = false, lineType = LineType.Dotted)
        val candidate = ShapeCandidate(
            kind = ShapeKind.Rectangle,
            left = 100f, top = 200f, right = 300f, bottom = 320f,
            startX = 100f, startY = 200f, endX = 300f, endY = 320f,
            confidence = 0.92f,
        )

        val placed = ready.createRecognizedShape(candidate, pen)
        val shapes = placed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>()
        assertEquals(ready.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().size + 1, shapes.size)
        val shape = shapes.last()
        assertEquals(ShapeKind.Rectangle, shape.kind)
        assertEquals(4, shape.segments.size)
        assertEquals(100f, shape.x); assertEquals(200f, shape.y)
        assertEquals(200f, shape.width); assertEquals(120f, shape.height)
        assertEquals(pen.normalized().colorArgb, shape.borderArgb)
        assertEquals(false, shape.borderFollowsTheme)
        assertEquals(6f, shape.borderWidth)
        assertEquals(LineType.Dotted, shape.lineType)
        assertEquals(null, shape.fillArgb)
        assertEquals(setOf(shape.id), placed.selectedObjectIds)
        assertEquals(emptySet<String>(), placed.selectedTextOutlineIds)
        assertEquals(null, placed.focusedTextOutlineId)
        assertEquals(ready.structuralUndo.size + 1, placed.structuralUndo.size)
        assertEquals(ready.selectedPage!!.document, placed.undoStructure().selectedPage!!.document)
    }

    @Test
    fun recognizedArrowKeepsTheStrokeDirectionInItsSegments() {
        val initial = WorkspaceState.demo().selectInkTool(InkTool.Pen)
        val candidate = ShapeCandidate(
            kind = ShapeKind.Arrow,
            left = 120f, top = 180f, right = 300f, bottom = 260f,
            startX = 300f, startY = 260f, endX = 120f, endY = 180f,
            confidence = 0.87f,
        )

        val placed = initial.createRecognizedShape(candidate, InkPenSettings())
        val arrow = placed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()
        val shaft = arrow.segments.first()
        assertEquals(ShapeKind.Arrow, arrow.kind)
        assertEquals(candidate.startX, shaft.x1)
        assertEquals(candidate.startY, shaft.y1)
        assertEquals(candidate.endX, shaft.x2)
        assertEquals(candidate.endY, shaft.y2)
    }

    @Test
    fun recognizedCurveUsesTheMatchedOrientationAndRemainsSmooth() {
        val initial = WorkspaceState.demo().selectInkTool(InkTool.Pen)
        val vertices = listOf(100f to 200f, 200f to 300f, 300f to 200f)
        val candidate = ShapeCandidate(ShapeKind.Curve, 100f, 200f, 300f, 300f,
            100f, 200f, 300f, 200f, 0.9f, vertices)
        val curve = initial.createRecognizedShape(candidate, InkPenSettings())
            .selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()

        assertEquals(2, curve.segments.size)
        assertEquals(300f, curve.segments.first().y2)
        assertTrue(curve.segments.all { it.cubic != null })
    }

    @Test
    fun recognizedWaveKeepsItsDrawnFrequency() {
        val initial = WorkspaceState.demo().selectInkTool(InkTool.Pen)
        val candidate = ShapeCandidate(ShapeKind.Sine, 100f, 200f, 460f, 300f,
            100f, 250f, 460f, 250f, 0.91f, waveFrequency = 3)

        val shape = initial.createRecognizedShape(candidate, InkPenSettings())
            .selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()

        assertEquals(ShapeKind.Sine, shape.kind)
        assertEquals(3, shape.waveFrequency)
        assertEquals(12, shape.segments.size)
    }

    @Test
    fun waveFrequencyAndEndHandlesEditTheSameShape() {
        val created = WorkspaceState.demo()
            .setShapeSettings(com.vivenotes.workspace.ShapeToolSettings(kind = ShapeKind.Sine))
            .toggleShapeTool().createShape(120f, 240f, 420f, 320f)
        val id = created.selectedObjectIds.single()

        val doubled = created.setWaveFrequency(id, 2)
        val wave = doubled.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().single()
        assertEquals(2, wave.waveFrequency)
        assertEquals(8, wave.segments.size)

        val stretched = doubled.moveShapeEnd(id, true, 540f, 900f)
        val changed = stretched.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().single()
        assertEquals(2, changed.waveFrequency)
        assertEquals(8, changed.segments.size)
        assertTrue(changed.width > wave.width)
        assertEquals(wave.y, changed.y, 0.01f)
        assertEquals(wave.height, changed.height, 0.01f)
    }

    @Test
    fun recognizedScaleneTriangleKeepsItsDrawnCorners() {
        val initial = WorkspaceState.demo().selectInkTool(InkTool.Pen)
        val corners = listOf(105f to 275f, 185f to 121f, 318f to 263f)
        val candidate = ShapeCandidate(
            kind = ShapeKind.Triangle,
            left = 105f, top = 121f, right = 318f, bottom = 275f,
            startX = 105f, startY = 275f, endX = 105f, endY = 275f,
            confidence = 0.88f,
            vertices = corners,
        )

        val placed = initial.createRecognizedShape(candidate, InkPenSettings())
        val shape = placed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()
        assertEquals(ShapeKind.Triangle, shape.kind)
        assertEquals(3, shape.segments.size)
        corners.forEachIndexed { index, from ->
            val to = corners[(index + 1) % corners.size]
            val edge = shape.segments[index]
            assertEquals(from.first, edge.x1)
            assertEquals(from.second, edge.y1)
            assertEquals(to.first, edge.x2)
            assertEquals(to.second, edge.y2)
        }
        // The bounds must cover the drawn corners, not a symmetrical box template.
        assertEquals(105f, shape.x)
        assertEquals(121f, shape.y)
        assertEquals(318f - 105f, shape.width)
        assertEquals(275f - 121f, shape.height)
        assertEquals(initial.structuralUndo.size + 1, placed.structuralUndo.size)
        assertEquals(initial.selectedPage!!.document, placed.undoStructure().selectedPage!!.document)
    }

    @Test
    fun changingAShapeStyleReseedsTheSelectedVariantInPlace() {
        val first = shapeOutline("first", 100f, fillArgb = 0xFF112233.toInt())
        val second = shapeOutline("second", 300f)
        val base = WorkspaceState.demo().updatePage(WorkspaceState.demo().selectedPageId) {
            it.copy(document = PageDoc(outlines = listOf(first, second)))
        }.copy(selectedObjectIds = setOf("first"))

        val changed = base.setSelectedShapeKind(ShapeKind.RoundedRectangle)
        val outlines = changed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>()

        assertEquals(2, outlines.size)
        assertEquals("first", outlines[0].id, "the shape is replaced, not duplicated")
        assertEquals(ShapeKind.RoundedRectangle, outlines[0].kind)
        assertEquals(first.x, outlines[0].x, 0.01f)
        assertEquals(first.y, outlines[0].y, 0.01f)
        assertEquals(first.width, outlines[0].width, 0.01f)
        assertEquals(first.height, outlines[0].height, 0.01f)
        assertEquals(first.borderArgb, outlines[0].borderArgb)
        assertEquals(first.lineType, outlines[0].lineType)
        assertEquals(first.fillArgb, outlines[0].fillArgb)
        assertEquals(ShapeKind.Rectangle, outlines[1].kind, "an unselected shape keeps its variant")
        assertEquals(base.structuralUndo.size + 1, changed.structuralUndo.size)
        assertEquals(first, changed.undoStructure().selectedPage!!.document.outlines[0])
    }

    @Test
    fun changingAShapeStyleCannotCrossRecognitionFamilies() {
        val shape = shapeOutline("shape", 100f)
        val base = WorkspaceState.demo().updatePage(WorkspaceState.demo().selectedPageId) {
            it.copy(document = PageDoc(outlines = listOf(shape)))
        }.copy(selectedObjectIds = setOf("shape"))

        assertSame(base, base.setSelectedShapeKind(ShapeKind.Ellipse))
    }

    @Test
    fun polygonStyleCannotChangeCornerCount() {
        val initial = WorkspaceState.demo().toggleShapeTool()
            .setShapeSettings(ShapeToolSettings(kind = ShapeKind.Triangle))
            .createShape(200f, 300f, 400f, 430f)
        assertSame(initial, initial.setSelectedShapeKind(ShapeKind.Pentagon))
        assertSame(initial, initial.setSelectedShapeKind(ShapeKind.Hexagon))
        val changed = initial.setSelectedShapeKind(ShapeKind.RightTriangle)
        assertEquals(ShapeKind.RightTriangle, (changed.selectedPrimeObjects.single() as Outline.Shape).kind)
    }

    @Test
    fun recognizedShapeAboveTheTitleFloorIsRefused() {
        val initial = WorkspaceState.demo().selectInkTool(InkTool.Pen)
        val floor = initial.selectedPage!!.document.style.titleFloor
        val candidate = ShapeCandidate(
            kind = ShapeKind.Rectangle,
            left = 100f, top = floor - 1f, right = 300f, bottom = floor + 80f,
            startX = 100f, startY = floor - 1f, endX = 300f, endY = floor + 80f,
            confidence = 0.75f,
        )

        assertSame(initial, initial.createRecognizedShape(candidate, InkPenSettings()))
    }

    @Test
    fun recognizedPreferencesKeepTheMainSwitchAndTheSelectedKinds() {
        val initial = WorkspaceState.demo()
        assertEquals(ShapeKind.onPage(PAGE_BASIC).toSet(), initial.recognitionSettings.enabledKinds)
        assertTrue(ShapeKind.onPage(PAGE_SOLID).none { it in initial.recognitionSettings.enabledKinds })
        assertTrue(initial.recognitionSettings.automatic)

        val chosen = ShapeRecognitionSettings(automatic = false,
            enabledKinds = setOf(ShapeKind.Line, ShapeKind.Arrow))
        val changed = initial.setRecognitionSettings(chosen)

        assertEquals(chosen, changed.recognitionSettings)
        assertTrue(chosen.enabledKinds.contains(ShapeKind.Arrow))
        assertFalse(chosen.allows(ShapeKind.Arrow), "the main switch gates every kind")
        val armed = chosen.copy(automatic = true)
        assertTrue(armed.allows(ShapeKind.Arrow))
        assertFalse(armed.allows(ShapeKind.Rectangle))
        assertEquals(setOf(ShapeKind.Rectangle), chosen.withKind(ShapeKind.Rectangle, true).enabledKinds -
            setOf(ShapeKind.Line, ShapeKind.Arrow))
        assertEquals(setOf(ShapeKind.Line), chosen.withKind(ShapeKind.Arrow, false).enabledKinds)
    }

    @Test
    fun pictureOnlySelectionsSetAndClearTheirBackgroundAsOneUndoStep() {
        val initial = WorkspaceState.demo()
        val first = Outline.Image(id = "picture-a", x = 100f, y = 400f, width = 80f, height = 80f, attachmentId = "fixture")
        val second = Outline.Image(id = "picture-b", x = 250f, y = 400f, width = 80f, height = 80f, attachmentId = "fixture")
        val pinned = Outline.Image(id = "picture-pinned", x = 100f, y = 600f, width = 80f, height = 80f,
            attachmentId = "fixture", lockGroup = "group")
        val shape = Outline.Shape(id = "shape", x = 400f, y = 400f,
            segments = listOf(ShapeSegment("segment", 400f, 400f, 480f, 480f)))
        val withObjects = initial.updatePage(initial.selectedPageId) {
            it.copy(document = it.document.copy(outlines = it.document.outlines + listOf(first, second, pinned, shape)))
        }
        fun WorkspaceState.background(id: String) =
            (selectedPage!!.document.outlines.first { it.id == id } as Outline.Image).backgroundArgb
        val blue = 0xFF2962FF.toInt()

        val pictures = withObjects.selectObjectsInRect(90f, 390f, 340f, 490f)
        assertEquals(setOf(first.id, second.id), pictures.selectedImages.map { it.id }.toSet())
        val colored = pictures.setSelectedImageBackground(blue)
        assertEquals(blue, colored.background(first.id))
        assertEquals(blue, colored.background(second.id))
        assertEquals(null, colored.background(pinned.id))
        assertEquals(pictures.structuralUndo.size + 1, colored.structuralUndo.size)
        assertEquals(colored, colored.setSelectedImageBackground(blue), "the same colour again is not an edit")
        val cleared = colored.setSelectedImageBackground(null)
        assertEquals(withObjects.selectedPage!!.document, cleared.selectedPage!!.document)
        assertEquals(colored.selectedPage!!.document, cleared.undoStructure().selectedPage!!.document)
        assertEquals(cleared.selectedPage!!.document, cleared.undoStructure().redoStructure().selectedPage!!.document)

        // Lock means stays put, not protected: a pinned picture still takes a background.
        assertEquals(blue, withObjects.selectObject(pinned.id).setSelectedImageBackground(blue).background(pinned.id))

        // Held with anything else there is no picture-only half to act on.
        val mixed = withObjects.selectObjectsInRect(90f, 390f, 490f, 490f)
        assertEquals(setOf(first.id, second.id, shape.id), mixed.selectedObjectIds)
        assertTrue(mixed.selectedImages.isEmpty())
        assertEquals(mixed, mixed.setSelectedImageBackground(blue))
        val withText = pictures.copy(selectedTextOutlineIds = setOf(withObjects.bodyTextOutline!!.id))
        assertTrue(withText.selectedImages.isEmpty())
        assertEquals(withText, withText.setSelectedImageBackground(blue))

        // A copy is the whole picture, background included.
        val pasted = colored.selectObject(first.id).copySelectedObjects().pasteCanvasAt(600f, 700f)
        assertEquals(blue, pasted.background(pasted.selectedObjectIds.single()))
    }

    @Test
    fun lineEndsRemainEditableAndClosedShapesHaveNoArmsAfterPlacement() {
        val line = WorkspaceState.demo().setShapeSettings(ShapeToolSettings(kind = ShapeKind.Arrow))
            .toggleShapeTool().createShape(200f, 300f, 350f, 350f)
        val arrow = line.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()
        assertEquals(2, arrow.ends().size)
        val moved = line.moveShapeEnd(arrow.id, true, 410f, 370f)
        assertEquals(410f, moved.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>()
            .last().ends().last().x)

        // The L shape is gone: a triangle's corners are resized, not pulled by an arm handle.
        val triangleState = WorkspaceState.demo().setShapeSettings(ShapeToolSettings(kind = ShapeKind.Triangle))
            .toggleShapeTool().createShape(200f, 300f, 350f, 400f)
        val triangle = triangleState.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().last()
        assertTrue(triangle.arms().isEmpty())
        val untouched = triangleState.moveShapeArm(triangle.id,
            com.vivenotes.model.ink.ShapeArm("", true, 0f, 0f,
                com.vivenotes.model.ink.ShapeAxis.Horizontal, 1f), 20f)
        assertEquals(triangle.segments, untouched.selectedPage!!.document.outlines
            .filterIsInstance<Outline.Shape>().last().segments)
    }

    @Test
    fun fontChoicesWithoutAnEditorApplyToTheNextTextBoxOnly() {
        val ready = WorkspaceState.demo().chooseFontFamily("lora").chooseFontSize(24)
        assertEquals("lora", ready.fontFamilyChoice)
        assertEquals(24, ready.fontSizeChoice)
        val placed = ready.toggleTextTool().createTextBox(100f, 200f)
        assertEquals(null, placed.nextFontFamily)
        assertEquals(null, placed.nextFontSize)
        val written = placed.editSelectedText("Hello", TextSelection(5))
        val marks = written.focusedTextOutline!!.blocks.first().runs.first().marks
        assertTrue(Mark.FontFamily("lora") in marks)
        assertTrue(Mark.FontSize(24) in marks)
        val next = written.createTextBox(200f, 300f).editSelectedText("Again", TextSelection(5))
        val nextMarks = next.focusedTextOutline!!.blocks.first().runs.first().marks
        assertTrue(Mark.FontFamily("sans-serif") in nextMarks)
        assertTrue(Mark.FontSize(15) in nextMarks)
    }

    @Test
    fun appDefaultsApplyToNewTextAndDraftPages() {
        val defaults = EditorDefaults(fontFamily = "inter", fontSize = 20, paper = PaperSize.A4)
        val state = WorkspaceState.demo().setEditorDefaults(defaults)
        val page = state.addPage()
        assertEquals(PaperSize.A4, page.selectedPage!!.document.style.paper)
        val placed = page.toggleTextTool().createTextBox(100f, 200f).editSelectedText("New", TextSelection(3))
        assertEquals(defaults.textMarks(), placed.focusedTextOutline!!.blocks.first().runs.first().marks)
        assertEquals(PaperSize.Auto, state.selectedPage!!.document.style.paper)
    }

    private fun WorkspaceState.sizes(): List<List<Int?>> = focusedTextOutline!!.blocks.map { block ->
        block.runs.map { run -> run.marks.filterIsInstance<Mark.FontSize>().singleOrNull()?.sp }
    }

    /** Reported: with the default size at 20, pasted text and what was written after it came out at 15. */
    @Test
    fun theDefaultSizeReachesPastedTextBlankLinesAndTextWrittenOverASelection() {
        val box = WorkspaceState.demo().setEditorDefaults(EditorDefaults(fontSize = 20))
            .toggleTextTool().createTextBox(100f, 200f)

        val pasted = box.pasteText("one\n\ntwo", keepFormatting = true, "<p>one</p><p>two</p>")
        assertEquals(listOf(listOf(20), emptyList(), listOf(20)), pasted.sizes())

        val blankLine = pasted.selectText(TextSelection(4))
        assertEquals(20, blankLine.fontSizeChoice, "the ribbon shows what typing on the blank line writes")
        assertEquals(listOf(listOf(20), listOf(20), listOf(20)),
            blankLine.editSelectedText("one\nx\ntwo", TextSelection(5)).sizes())
        assertEquals(listOf(listOf(20), listOf(20), listOf(20)), blankLine.pasteText("x", keepFormatting = false).sizes())

        val all = pasted.selectText(TextSelection(0, pasted.richText!!.text.length))
        assertEquals(listOf(listOf(20)), all.pasteText("replaced", keepFormatting = true).sizes(),
            "pasting over a selection keeps its size")
        assertEquals(listOf(listOf(20)), all.editSelectedText("", TextSelection(0)).editSelectedText("y", TextSelection(1))
            .sizes(), "and so does deleting it and typing")
    }

    @Test
    fun copiedTextWithoutASizeOfItsOwnPastesInTheDefault() {
        val demo = WorkspaceState.demo().setEditorDefaults(EditorDefaults(fontSize = 20))
        val copied = demo.focusTextBox(demo.bodyTextOutline!!.id).selectText(TextSelection(0, 6)).copySelectedText()
        assertEquals(listOf(emptyList<Int?>()), copied.textClipboard!!.blocks.map { block ->
            block.runs.mapNotNull { run -> run.marks.filterIsInstance<Mark.FontSize>().singleOrNull()?.sp } })

        val pasted = copied.toggleTextTool().createTextBox(100f, 900f).pasteText(copied.selectedText, keepFormatting = true)
        assertEquals(listOf(listOf(20)), pasted.sizes())
    }

    @Test
    fun aNewDefaultReachesTheEmptyBoxBeingEditedButNotASizeChosenForIt() {
        val box = WorkspaceState.demo().toggleTextTool().createTextBox(100f, 200f)
        val changed = box.setEditorDefaults(EditorDefaults(fontSize = 20))
        assertEquals(20, changed.fontSizeChoice)
        assertEquals(listOf(listOf(20)), changed.pasteText("pasted", keepFormatting = true).sizes())

        val chosen = box.chooseFontSize(24).setEditorDefaults(EditorDefaults(fontSize = 20))
        assertEquals(24, chosen.fontSizeChoice, "a size picked for this caret stays")

        val written = box.editSelectedText("Hello", TextSelection(5)).setEditorDefaults(EditorDefaults(fontSize = 20))
        assertEquals(15, written.fontSizeChoice, "beside text, typing still matches it")
    }

    @Test
    fun focusingABoxStartsInTheFormattingAtItsStart() {
        val demo = WorkspaceState.demo().setEditorDefaults(EditorDefaults(fontSize = 20))
        val id = demo.bodyTextOutline!!.id
        fun holding(vararg blocks: Block) = demo.updatePage(demo.selectedPageId) { page ->
            page.copy(document = page.document.copy(outlines = page.document.outlines.map { outline ->
                if (outline is Outline.Text && outline.id == id) outline.copy(blocks = blocks.toList()) else outline
            }))
        }

        val big = setOf(Mark.FontSize(28))
        assertEquals(big, holding(Block(id = "b", runs = listOf(Run("Big", big)))).focusTextBox(id).typingMarks,
            "focus from the keyboard writes like the text at the caret")
        assertEquals(EditorDefaults(fontSize = 20).textMarks(), holding(Block.of("")).focusTextBox(id).typingMarks,
            "a box holding an empty run is empty")
    }

    @Test
    fun pointerCommandClearsToolsAndCanvasSelection() {
        val initial = WorkspaceState.demo()
        val text = initial.toggleTextTool().focusTextBox(initial.bodyTextOutline!!.id)
        val pointer = text.selectPointer()
        assertFalse(pointer.textToolArmed)
        assertFalse(pointer.objectLassoArmed)
        assertEquals(null, pointer.focusedTextOutlineId)

        val lasso = initial.toggleObjectLasso().copy(selectedObjectIds = setOf("shape"))
        assertEquals(emptySet(), lasso.selectPointer().selectedObjectIds)
        assertFalse(lasso.selectPointer().objectLassoArmed)
    }

    @Test
    fun selectingSectionMovesSelectionToItsFirstPage() {
        val selected = WorkspaceState.demo().selectSection("chapter-2")

        assertEquals("calculus", selected.selectedNotebookId)
        assertEquals("chapter-2", selected.selectedSectionId)
        assertEquals("sequences", selected.selectedPageId)
    }

    @Test
    fun selectingPageFindsItsOwningNotebookAndSection() {
        val selected = WorkspaceState.demo().selectPage("meiosis")

        assertEquals("biology", selected.selectedNotebookId)
        assertEquals("cell-biology", selected.selectedSectionId)
        assertEquals("meiosis", selected.selectedPageId)
    }

    @Test
    fun editingPageDoesNotMutateOtherPages() {
        val initial = WorkspaceState.demo()
        val lectureBefore = initial.selectPage("lecture-notes").selectedPage

        val edited = initial.updateSelectedPage(
            title = "Finished homework",
            body = "First line\nSecond line",
        )

        assertEquals("Finished homework", edited.selectedPage?.title)
        assertEquals("First line", edited.selectedPage?.preview)
        assertEquals(lectureBefore, edited.selectPage("lecture-notes").selectedPage)
        assertNotEquals(initial.selectedPage, edited.selectedPage)
    }

    @Test
    fun addPageAppendsAndSelectsDraft() {
        val initial = WorkspaceState.demo()
        val withDraft = initial.addPage()

        assertEquals(initial.selectedSection!!.pages.size + 1, withDraft.selectedSection!!.pages.size)
        assertEquals("Untitled page", withDraft.selectedPage?.title)
        assertEquals(withDraft.selectedSection?.pages?.last()?.id, withDraft.selectedPageId)
    }

    @Test
    fun formattingTheSelectedPagePreservesOtherTextOutlines() {
        val initial = WorkspaceState.demo()
        val page = requireNotNull(initial.selectedPage)
        val extra = Outline.Text(id = "other", blocks = listOf(Block.of("keep me")))
        val withExtra = initial.copy(notebooks = initial.notebooks.map { notebook ->
            notebook.copy(sections = notebook.sections.map { section ->
                section.copy(pages = section.pages.map { candidate ->
                    if (candidate.id == page.id) candidate.copy(
                        document = candidate.document.copy(outlines = candidate.document.outlines + extra),
                    ) else candidate
                })
            })
        })

        val formatted = withExtra.focusBody().selectText(TextSelection(0, 6)).toggleSelectedMark(Mark.Bold)

        assertEquals(extra, formatted.selectedPage?.document?.outlines?.last())
        assertEquals(Mark.Bold, formatted.richText?.blocks?.first()?.runs?.first()?.marks?.single())
    }

    @Test
    fun textToolCreatesOnlyOnCanvasAndFocusedOutlineGetsFormatting() {
        val initial = WorkspaceState.demo()
        val firstId = initial.bodyTextOutline!!.id
        assertEquals(initial, initial.createTextBox(20f, 150f))
        val armed = initial.toggleTextTool()
        assertEquals(armed, armed.createTextBox(20f, 50f))
        val created = armed.createTextBox(30f, 150f)
        val second = created.focusedTextOutline!!
        assertNotEquals(firstId, second.id)
        assertEquals(30f, second.x)
        assertEquals(150f, second.y)
        val edited = created.editSelectedText("second", TextSelection(6))
            .selectText(TextSelection(0, 6)).toggleSelectedMark(Mark.Bold)
        assertEquals("second", edited.richText?.text)
        assertTrue(Mark.Bold in edited.focusedTextOutline!!.blocks.first().runs.first().marks)
        assertFalse(Mark.Bold in (edited.selectedPage!!.document.outlines.first() as Outline.Text)
            .blocks.first().runs.first().marks)
        assertFalse(edited.toggleTextTool().textToolArmed)
    }

    @Test
    fun movingTextPlacementDiscardsUnwrittenBoxesButKeepsWrittenOnes() {
        val initial = WorkspaceState.demo().toggleTextTool()
        val first = initial.createTextBox(100f, 300f)
        val second = first.createTextBox(300f, 400f)
        assertEquals(1, second.selectedPage!!.document.outlines.filterIsInstance<Outline.Text>()
            .count { it.blocks.all { block -> block.text.isBlank() } })
        assertTrue(second.selectedPage!!.document.outlines.none { it.id == first.focusedTextOutlineId })

        val written = second.editSelectedText("kept", TextSelection(4))
        val third = written.createTextBox(500f, 500f)
        assertTrue(third.selectedPage!!.document.outlines.any { it.id == second.focusedTextOutlineId })
        assertTrue(third.selectedPage!!.document.outlines.any { it.id == third.focusedTextOutlineId })
        val dismissed = third.selectPointer()
        assertTrue(dismissed.selectedPage!!.document.outlines.none { it.id == third.focusedTextOutlineId })
        assertTrue(dismissed.selectedPage!!.document.outlines.any { it.id == second.focusedTextOutlineId })
        assertEquals(emptyList(), dismissed.structuralRedo)

        val abandoned = second.createTextBox(700f, 600f).selectPointer()
        assertTrue(abandoned.selectedPage!!.document.outlines.none { it.id == second.focusedTextOutlineId })
        assertTrue(abandoned.structuralUndo.isEmpty())
        assertEquals(abandoned.selectedPage!!.document, abandoned.undoStructure().selectedPage!!.document)
    }

    @Test
    fun leavingPageDiscardsUnwrittenTextPlacement() {
        val initial = WorkspaceState.demo().toggleTextTool().createTextBox(300f, 350f)
        val id = initial.focusedTextOutlineId!!
        val returned = initial.selectPage("sequences").selectPage(initial.selectedPageId)

        assertTrue(returned.selectedPage!!.document.outlines.none { it.id == id })
    }

    @Test
    fun lassoSelectsWrittenTextBoxesAsCanvasObjects() {
        val first = WorkspaceState.demo().toggleTextTool().createTextBox(300f, 350f)
            .editSelectedText("one", TextSelection(3))
        val firstId = first.focusedTextOutlineId!!
        val second = first.createTextBox(500f, 420f).editSelectedText("two", TextSelection(3))
        val secondId = second.focusedTextOutlineId!!
        val selected = second.toggleObjectLasso().selectObjectsInRect(250f, 300f, 800f, 600f)

        assertEquals(setOf(firstId, secondId), selected.selectedTextOutlineIds)
        assertEquals(setOf(firstId, secondId), selected.copySelectedObjects().canvasClipboard.texts
            .map { it.id }.toSet())
        val moved = selected.moveSelectedObjects(20f, 30f)
        assertEquals(320f, moved.selectedPage!!.document.outlines.filterIsInstance<Outline.Text>()
            .first { it.id == firstId }.x)
        assertTrue(moved.deleteSelectedObjects().selectedPage!!.document.outlines
            .none { it.id == firstId || it.id == secondId })
    }

    @Test
    fun mixedLassoSelectsTextAndMovablePrimeObjectsButSkipsLocks() {
        val initial = WorkspaceState.demo()
        val page = initial.selectedPage!!
        val text = Outline.Text.empty(y = 350f).copy(x = 300f, blocks = listOf(Block.of("note")))
        val movable = Outline.Shape(id = "movable", x = 450f, y = 350f)
        val locked = Outline.Image(id = "locked", x = 600f, y = 350f,
            width = 80f, height = 80f, attachmentId = "fixture", lockGroup = "group")
        val withObjects = initial.copy(notebooks = initial.notebooks.map { notebook ->
            notebook.copy(sections = notebook.sections.map { section ->
                section.copy(pages = section.pages.map { candidate ->
                    if (candidate.id == page.id) candidate.copy(document = candidate.document.copy(
                        outlines = candidate.document.outlines + listOf(text, movable, locked)))
                    else candidate
                })
            })
        })

        val selected = withObjects.selectObjectsInRect(250f, 300f, 750f, 600f)
        assertEquals(setOf(text.id), selected.selectedTextOutlineIds)
        assertEquals(setOf(movable.id), selected.selectedObjectIds)
        val copied = selected.copySelectedObjects().canvasClipboard
        assertEquals(setOf(text.id), copied.texts.map { it.id }.toSet())
        assertEquals(setOf(movable.id), copied.objects.map { it.id }.toSet())
    }

    @Test
    fun textBoxClipboardPreservesStyledBlocksAndMintsNewIds() {
        val initial = WorkspaceState.demo().focusBody().selectText(TextSelection(0, 6))
            .toggleSelectedMark(Mark.Bold)
        val source = initial.focusedTextOutline!!
        val copied = initial.copyTextBox(source.id)
        val pasted = copied.pasteCanvasAt(300f, 200f)
        val duplicate = pasted.focusedTextOutline!!
        assertEquals(300f, duplicate.x)
        assertEquals(200f, duplicate.y)
        assertNotEquals(source.id, duplicate.id)
        assertNotEquals(source.blocks.first().id, duplicate.blocks.first().id)
        assertEquals(source.blocks.first().runs, duplicate.blocks.first().runs)
        assertEquals(source.id, copied.canvasClipboard.texts.single().id)
        val document = pasted.selectedPage!!.document
        assertEquals(document, JsonDocumentCodec.decode(JsonDocumentCodec.encode(document)))
    }

    @Test
    fun textBoxBoundsDeleteLastAndUndoRedoAreStructural() {
        val initial = WorkspaceState.demo()
        val id = initial.bodyTextOutline!!.id
        val moved = initial.moveTextBox(id, -500f, -500f)
            .resizeTextBox(id, width = 10f, minHeight = 5000f)
        assertEquals(0f, moved.bodyTextOutline!!.x)
        assertEquals(0f, moved.bodyTextOutline!!.y)
        assertEquals(120f, moved.bodyTextOutline!!.width)
        assertEquals(4000f, moved.bodyTextOutline!!.minHeight)
        val deleted = moved.deleteTextBox(id)
        assertTrue(deleted.selectedPage!!.document.outlines.isEmpty())
        assertEquals(null, deleted.richText)
        assertEquals(moved.selectedPage!!.document, deleted.undoStructure().selectedPage!!.document)
        assertEquals(deleted.selectedPage!!.document, deleted.undoStructure().redoStructure().selectedPage!!.document)
    }

    @Test
    fun liveCanvasTransformsKeepOneStructuralUndoSnapshotPerGesture() {
        val initial = WorkspaceState.demo()
        val id = initial.bodyTextOutline!!.id
        val first = initial.moveTextBox(id, 20f, 10f)
        val second = first.moveTextBox(id, 15f, 5f, recordHistory = false)
        val resized = second.resizeTextBox(id, width = second.bodyTextOutline!!.width + 30f,
            minHeight = second.bodyTextOutline!!.minHeight + 40f)
            .resizeTextBox(id, width = second.bodyTextOutline!!.width + 50f,
                minHeight = second.bodyTextOutline!!.minHeight + 60f, recordHistory = false)

        assertEquals(initial.structuralUndo.size + 2, resized.structuralUndo.size)
        val beforeResize = resized.undoStructure()
        assertEquals(second.bodyTextOutline!!.width, beforeResize.bodyTextOutline!!.width)
        assertEquals(second.bodyTextOutline!!.minHeight, beforeResize.bodyTextOutline!!.minHeight)
        assertEquals(initial.bodyTextOutline!!.x, beforeResize.undoStructure().bodyTextOutline!!.x)
    }

    @Test
    fun primeLockWideningLassoAndClipboard() {
        val initial = WorkspaceState.demo()
        val page = initial.selectedPage!!
        val first = Outline.Shape(id = "shape-a", x = 10f, y = 200f,
            segments = listOf(ShapeSegment("segment-a", 10f, 200f, 130f, 280f)))
        val second = Outline.Image(id = "image-b", x = 200f, y = 200f,
            width = 80f, height = 80f, attachmentId = "fixture")
        val third = Outline.Equation(id = "equation-c", x = 350f, y = 200f)
        val withObjects = initial.copy(notebooks = initial.notebooks.map { notebook ->
            notebook.copy(sections = notebook.sections.map { section ->
                section.copy(pages = section.pages.map {
                    if (it.id == page.id) it.copy(document = it.document.copy(
                        outlines = it.document.outlines.map { outline ->
                            if (outline is Outline.Text) outline.copy(x = 800f) else outline
                        } + listOf(first, second, third))) else it
                })
            })
        })
        val locked = withObjects.selectObjectsInRect(0f, 180f, 300f, 310f).toggleObjectLock()
        assertTrue(locked.selectedObjectsLocked)
        assertEquals(setOf("shape-a", "image-b"), locked.selectObject("shape-a").selectedObjectIds)
        assertEquals(locked.selectedPage!!.document, locked.moveSelectedObjects(10f, 10f).selectedPage!!.document)
        assertEquals(setOf("equation-c"), locked.selectObjectsInRect(0f, 180f, 500f, 310f).selectedObjectIds)
        val selected = locked.selectObject("shape-a").copySelectedObjects()
        assertEquals(2, selected.canvasClipboard.objects.size)
        val pasted = selected.pasteCanvasAt(500f, 400f)
        assertEquals(2, pasted.selectedObjectIds.size)
        assertTrue(pasted.selectedPage!!.document.outlines.filter { it.id in pasted.selectedObjectIds }
            .all { it.lockGroup == null })
        assertNotEquals("segment-a", pasted.selectedPage!!.document.outlines
            .filterIsInstance<Outline.Shape>().last().segments.single().id)
        val recolored = selected.colorSelectedObjects(0xFFE53935.toInt())
        assertEquals(0xFFE53935.toInt(), (recolored.selectedPage!!.document.outlines
            .first { it.id == "shape-a" } as Outline.Shape).borderArgb)
        assertEquals(locked.selectedPage!!.document,
            locked.selectObject("shape-a").toggleObjectLock().undoStructure().selectedPage!!.document)
        val moved = withObjects.selectObject("shape-a").moveSelectedObjects(30f, 20f)
        assertEquals(40f, (moved.selectedPage!!.document.outlines.first {
            it.id == "shape-a" } as Outline.Shape).x)
        val resized = withObjects.selectObject("shape-a")
            .resizeSelectedObjects(anchorX = 10f, anchorY = 200f, scaleX = 2f, scaleY = 2f)
        assertEquals(240f, (resized.selectedPage!!.document.outlines.first {
            it.id == "shape-a" } as Outline.Shape).width)
    }

    @Test
    fun pictureLandsInsideTheVisibleCornerBelowTheTitleAtItsOwnAspect() {
        val initial = WorkspaceState.demo()
        val picture = ImportedPicture("a".repeat(64), pixelWidth = 800, pixelHeight = 400)

        val top = initial.insertPicture(initial.selectedPageId, picture, viewLeft = 0f, viewTop = 0f)
        val image = top.selectedPage!!.document.outlines.filterIsInstance<Outline.Image>().single()
        assertEquals(WorkspaceState.PICTURE_INSERT_MARGIN, image.x)
        assertEquals(PageStyle.TITLE_BAND_DP, image.y, "a picture must not land on the page header")
        assertEquals(Outline.Image.DEFAULT_WIDTH, image.width)
        assertEquals(Outline.Image.DEFAULT_WIDTH / 2, image.height)
        assertEquals(picture.attachmentId, image.attachmentId)
        assertTrue(top.structuralUndo.isNotEmpty(), "inserting a picture is undoable")
        assertEquals(initial.selectedPage!!.document, top.undoStructure().selectedPage!!.document)

        val scrolled = initial.toggleTextTool()
            .insertPicture(initial.selectedPageId, picture, viewLeft = 300f, viewTop = 900f)
        val placed = scrolled.selectedPage!!.document.outlines.filterIsInstance<Outline.Image>().single()
        assertEquals(324f, placed.x)
        assertEquals(924f, placed.y)
        assertFalse(scrolled.textToolArmed, "nothing stays armed, so the next click reaches the picture")
    }

    @Test
    fun pictureChosenForAnotherPageIsNotInserted() {
        val initial = WorkspaceState.demo()
        val moved = initial.selectPage("lecture-notes")
        val picture = ImportedPicture("b".repeat(64), 10, 10)
        assertEquals(moved, moved.insertPicture("homework-1", picture, 0f, 0f))
        val unreadable = initial.updatePage(initial.selectedPageId) { it.copy(content = PageContent.Unreadable) }
        assertEquals(unreadable, unreadable.insertPicture(initial.selectedPageId, picture, 0f, 0f))
    }

    @Test
    fun droppedPicturesStartAtTheDropPointOneBelowAnotherInOneUndoStep() {
        val initial = WorkspaceState.demo().toggleTextTool()
        val wide = ImportedPicture("c".repeat(64), pixelWidth = 800, pixelHeight = 400)
        val square = ImportedPicture("d".repeat(64), pixelWidth = 50, pixelHeight = 50)

        val dropped = initial.dropPictures(initial.selectedPageId, listOf(wide, square), x = 410f, y = 520f)
        val images = dropped.selectedPage!!.document.outlines.filterIsInstance<Outline.Image>()
        assertEquals(listOf(wide.attachmentId, square.attachmentId), images.map { it.attachmentId }, "in the order dropped")
        assertEquals(listOf(410f, 410f), images.map { it.x }, "no margin: the corner is where the pointer was")
        assertEquals(520f, images[0].y)
        assertEquals(Outline.Image.DEFAULT_WIDTH / 2, images[0].height)
        assertEquals(520f + images[0].height + WorkspaceState.PICTURE_INSERT_MARGIN, images[1].y)
        assertEquals(Outline.Image.DEFAULT_WIDTH, images[1].height)
        assertTrue(dropped.selectedObjectIds.isEmpty(), "nothing selected, as after the Picture button")
        assertFalse(dropped.textToolArmed)
        assertEquals(initial.structuralUndo.size + 1, dropped.structuralUndo.size, "one drop, one undo step")
        assertEquals(initial.selectedPage!!.document, dropped.undoStructure().selectedPage!!.document)
    }

    @Test
    fun aPictureDroppedOnThePageHeaderGoesJustBelowIt() {
        val initial = WorkspaceState.demo()
        val picture = ImportedPicture("e".repeat(64), 100, 100)

        val dropped = initial.dropPictures(initial.selectedPageId, listOf(picture), x = -30f, y = 4f)
        val image = dropped.selectedPage!!.document.outlines.filterIsInstance<Outline.Image>().single()
        assertEquals(0f, image.x)
        assertEquals(PageStyle.TITLE_BAND_DP, image.y)
    }

    @Test
    fun aDropForAPageThatIsNoLongerOpenOrEditableChangesNothing() {
        val initial = WorkspaceState.demo()
        val picture = ImportedPicture("f".repeat(64), 10, 10)
        val moved = initial.selectPage("lecture-notes")
        assertEquals(moved, moved.dropPictures("homework-1", listOf(picture), 100f, 200f))
        val unreadable = initial.updatePage(initial.selectedPageId) { it.copy(content = PageContent.Unreadable) }
        assertEquals(unreadable, unreadable.dropPictures(initial.selectedPageId, listOf(picture), 100f, 200f))
        assertEquals(initial, initial.dropPictures(initial.selectedPageId, emptyList(), 100f, 200f))
    }

    @Test
    fun todoTicksInATextBoxThatIsNotFocused() {
        val initial = WorkspaceState.demo()
        val outline = initial.bodyTextOutline!!
        val listed = initial.focusBody().selectText(TextSelection(0)).setSelectedBlockType(BlockType.Todo).clearCanvasFocus()
        val block = listed.selectedPage!!.document.outlines.filterIsInstance<Outline.Text>()
            .single { it.id == outline.id }.blocks.first()
        assertEquals(false, block.checked)

        val ticked = listed.toggleTodo(outline.id, block.id)
        assertEquals(true, ticked.selectedPage!!.document.outlines.filterIsInstance<Outline.Text>()
            .single { it.id == outline.id }.blocks.first().checked)
        assertEquals(listed, listed.toggleTodo(outline.id, "not-a-block"))
    }

    @Test
    fun linkCommandEditsTheFocusedTextBox() {
        val linked = WorkspaceState.demo().focusBody().selectText(TextSelection(0, 6))
            .insertLink("Review", "https://example.com")
        val runs = linked.richText!!.blocks.first().runs
        assertEquals(Run("Review", setOf(Mark.Link("https://example.com"))), runs.first())
        assertEquals(TextSelection(6), linked.editorSelection)
    }

    /** Regression: with no text box focused, text commands edited the page's first box anyway. */
    @Test
    fun textCommandsNeedAFocusedTextBox() {
        val unfocused = WorkspaceState.demo()
        assertEquals(null, unfocused.focusedTextOutline)
        assertEquals(null, unfocused.richText)
        listOf<(WorkspaceState) -> WorkspaceState>(
            { it.selectText(TextSelection(0, 6)) },
            { it.toggleSelectedMark(Mark.Bold) },
            { it.setSelectedBlockType(BlockType.Bullet) },
            { it.indentSelectedText(1) },
            { it.clearSelectedFormatting() },
            { it.insertLink("Review", "https://example.com") },
            { it.replaceSelectedText("pasted") },
        ).forEach { command -> assertEquals(unfocused, command(unfocused)) }

        val focused = unfocused.focusBody().selectText(TextSelection(0, 6)).toggleSelectedMark(Mark.Bold)
        assertTrue(Mark.Bold in focused.richText!!.blocks.first().runs.first().marks)
        val left = focused.clearCanvasFocus()
        assertEquals(left, left.setSelectedBlockType(BlockType.Bullet), "a box that was left is not edited")
    }

    @Test
    fun theBodyIsTheFirstTextBoxWhateverIsFocused() {
        val initial = WorkspaceState.demo()
        val second = initial.toggleTextTool().createTextBox(40f, 600f).editSelectedText("other", TextSelection(5))
        val edited = second.updateSelectedPage(body = "Replaced")
        assertEquals("Replaced", edited.selectedPage!!.body)
        assertEquals("other", edited.richText!!.text, "the focused box is not the body")
    }

    @Test
    fun forcedShapeRecognitionReplacesSelectedInkInOneUndoStep() {
        val (ready, selection, beforeInk) = forcedRecognitionState(setOf(ShapeKind.Rectangle))

        val result = ready.forceShapeRecognition(selection)
        assertNull(result.reason)
        val placed = result.state
        val shape = placed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().single()
        assertEquals(ShapeKind.Rectangle, shape.kind)
        assertEquals(100f, shape.x, 0.01f)
        assertEquals(120f, shape.y, 0.01f)
        assertEquals(200f, shape.width, 0.01f)
        assertEquals(160f, shape.height, 0.01f)
        assertEquals(0xff336699.toInt(), shape.borderArgb, "the shape keeps the ink's colour")
        assertEquals(false, shape.borderFollowsTheme)
        assertEquals(4f, shape.borderWidth, "the shape keeps the stroke's width")
        assertEquals(emptyList<VisibleInkStroke>(), placed.selectedPage!!.ink!!.strokes)
        assertEquals(null, placed.selectedInk)
        assertEquals(setOf(shape.id), placed.selectedObjectIds)
        assertEquals(ready.structuralUndo.size + 1, placed.structuralUndo.size)
        val undone = placed.undoStructure()
        assertEquals(beforeInk, undone.selectedPage!!.ink)
        assertEquals(ready.selectedPage!!.document, undone.selectedPage!!.document)
    }

    @Test
    fun forcedShapeRecognitionIgnoresDisabledKindsAndTheAutomaticSwitch() {
        val (ready, selection, _) = forcedRecognitionState(emptySet())

        val result = ready.forceShapeRecognition(selection)
        assertNull(result.reason)
        val placed = result.state
        assertEquals(ShapeKind.Rectangle,
            placed.selectedPage!!.document.outlines.filterIsInstance<Outline.Shape>().single().kind)
    }

    @Test
    fun forcedShapeRecognitionLeavesUnreadableInkAlone() {
        val scribble = floatArrayOf(100f, 100f, 300f, 260f, 100f, 260f, 300f, 100f, 200f, 180f)
        val (ready, selection, _) = forcedRecognitionState(ShapeKind.entries.toSet(), scribble)

        val result = ready.forceShapeRecognition(selection)
        assertEquals(Strings.shape_recognition_failed_not_recognized, result.reason)
        assertSame(ready, result.state)
    }

    private class HeldRecognition(
        override val page: InkPage,
        override val targetIds: Set<String>,
        private val points: FloatArray,
        private val deletion: InkSelectionChange,
    ) : InkSelection {
        override val bounds = InkSelectionBounds(100f, 120f, 300f, 280f)
        override fun recognitionPoints(): FloatArray = points
        override fun move(dx: Float, dy: Float): InkSelectionChange? = null
        override fun delete(): InkSelectionChange = deletion
    }

    private fun forcedRecognitionState(
        enabledKinds: Set<ShapeKind>,
        points: FloatArray = rectanglePoints(100f, 120f, 300f, 280f),
    ): Triple<WorkspaceState, HeldRecognition, InkPage> {
        val samples = points.asList().chunked(2).map { (x, y) -> InkSample(x, y) }
        val base = WorkspaceState.demo()
        val ink = InkPage(base.selectedPageId,
            listOf(VisibleInkStroke("ink", "marker", 1, 4f, 0xff336699.toInt(), false, samples)))
        val deletion = InkSelectionChange(ink, ink.copy(strokes = emptyList()),
            listOf(InkEdit.EraseStrokes(setOf("ink"))),
            listOf(InkEdit.RestoreStrokes(setOf("ink"), ink)))
        val selection = HeldRecognition(ink, setOf("ink"), points, deletion)
        val ready = base.updatePage(base.selectedPageId) { page ->
            page.copy(document = PageDoc(outlines = emptyList()), ink = ink)
        }.copy(selectedInk = selection).setRecognitionSettings(
            ShapeRecognitionSettings(automatic = false, enabledKinds = enabledKinds))
        return Triple(ready, selection, ink)
    }

    private fun shapeOutline(
        id: String,
        x: Float,
        kind: ShapeKind = ShapeKind.Rectangle,
        fillArgb: Int? = null,
    ): Outline.Shape {
        var segment = 0
        return Outline.Shape(
            id = id, kind = kind,
            segments = seedSegments(kind, x, 200f, x + 120f, 280f) { "seg-${id}-${segment++}" },
            borderArgb = 0xFF334455.toInt(), borderWidth = 3f,
            lineType = LineType.Dashed, fillArgb = fillArgb,
        ).withRecomputedBounds()
    }

    private fun rectanglePoints(left: Float, top: Float, right: Float, bottom: Float): FloatArray {
        val corners = listOf(left to top, right to top, right to bottom, left to bottom, left to top)
        val points = ArrayList<Float>()
        for (index in 0 until corners.size - 1) {
            val (fromX, fromY) = corners[index]
            val (toX, toY) = corners[index + 1]
            repeat(24) { step ->
                val t = step / 23f
                points += fromX + (toX - fromX) * t
                points += fromY + (toY - fromY) * t
            }
        }
        return points.toFloatArray()
    }
}
