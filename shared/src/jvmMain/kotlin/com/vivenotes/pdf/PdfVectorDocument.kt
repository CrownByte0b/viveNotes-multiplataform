package com.vivenotes.pdf

import org.apache.batik.anim.dom.SAXSVGDocumentFactory
import org.apache.batik.bridge.BridgeContext
import org.apache.batik.bridge.DocumentLoader
import org.apache.batik.bridge.GVTBuilder
import org.apache.batik.bridge.UserAgentAdapter
import org.apache.batik.gvt.CompositeGraphicsNode
import org.apache.batik.gvt.GraphicsNode
import org.apache.batik.gvt.ShapeNode
import org.apache.batik.util.XMLResourceDescriptor
import org.apache.fop.pdf.PDFGState
import org.apache.fop.pdf.PDFObject
import org.apache.fop.svg.PDFDocumentGraphics2D
import org.apache.xmlgraphics.java2d.GraphicContext
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.DynamicMemoryWStream
import org.jetbrains.skia.Rect
import org.jetbrains.skia.svg.SVGCanvas
import java.awt.geom.Area
import java.io.OutputStream

/** Android PdfDocument's desktop adapter: Skia paths, glyphs and embedded pictures stay vector PDF. */
internal class PdfVectorDocument(stream: OutputStream, private val width: Int, private val height: Int) : AutoCloseable {
    private val graphics = BlendingPdfGraphics().apply {
        graphicContext = GraphicContext()
        deviceDPI = 72f
        setupDocument(stream, width, height)
    }

    /** One sheet, everything [draw] paints, as it paints it. */
    fun sheet(draw: (Canvas) -> Unit) = sheetInPasses { it.paint(draw) }

    /** One sheet painted in passes, in the order [draw] gives them; see [SheetPass]. */
    fun sheetInPasses(draw: (VectorSheet) -> Unit) {
        draw(object : VectorSheet {
            override fun paint(draw: (Canvas) -> Unit) = painted(draw) { node -> node.paint(graphics) }

            override fun layer(colorArgb: Int, darkPage: Boolean, draw: (Canvas) -> Unit) = painted(draw) { node ->
                val shapes = ArrayList<Area>()
                collect(node, null, shapes)
                val union = union(shapes) ?: return@painted
                graphics.fillBlended(union, colorArgb, if (darkPage) "Lighten" else "Darken")
            }
        })
        graphics.nextPage()
    }

    /** [draw] recorded as SVG, read back as Batik's graphics tree, and handed to [use]. */
    private fun painted(draw: (Canvas) -> Unit, use: (GraphicsNode) -> Unit) {
        val svg = DynamicMemoryWStream().use { output ->
            // Outlined glyphs retain the same bundled/system font metrics on every PDF reader.
            SVGCanvas.make(Rect.makeWH(width.toFloat(), height.toFloat()), output,
                convertTextToPaths = true, prettyXML = false).use(draw)
            ByteArray(output.bytesWritten()).also { output.read(it, 0, it.size) }
        }
        val factory = SAXSVGDocumentFactory(XMLResourceDescriptor.getXMLParserClassName())
        val document = svg.inputStream().use { factory.createSVGDocument(null, it) }
        val userAgent = UserAgentAdapter()
        val bridge = BridgeContext(userAgent, DocumentLoader(userAgent))
        try {
            use(GVTBuilder().build(bridge, document))
        } finally {
            bridge.dispose()
        }
    }

    /** Every filled shape under [node], where it lands on the sheet, cut by the clips above it. */
    private fun collect(node: GraphicsNode, clip: Area?, into: MutableList<Area>) {
        val clipped = node.clip?.clipPath?.let { path ->
            Area(node.globalTransform.createTransformedShape(path)).also { own -> clip?.let(own::intersect) }
        } ?: clip
        when (node) {
            is ShapeNode -> node.shape?.let { shape ->
                into += Area(node.globalTransform.createTransformedShape(shape)).also { area -> clipped?.let(area::intersect) }
            }
            is CompositeGraphicsNode -> node.children.forEach { collect(it as GraphicsNode, clipped, into) }
        }
    }

    override fun close() {
        try { graphics.finish() } finally { graphics.dispose() }
    }

    /** What a sheet's passes are painted with. */
    interface VectorSheet {
        /** Paints [draw] as it is: paths, glyphs and pictures stay vector. */
        fun paint(draw: (Canvas) -> Unit)

        /**
         * A highlighter layer (see `HighlighterLayers`): the union of [draw]'s fills, filled once in
         * [colorArgb], its alpha applied once and blended darken, or lighten on a [darkPage]. One shape
         * rather than a transparency group, which SVG has no vector form for: the strokes in a layer
         * share one colour, so their union is the layer.
         */
        fun layer(colorArgb: Int, darkPage: Boolean, draw: (Canvas) -> Unit)
    }
}

/** Unions [areas] pairwise, so each merge is of two shapes of like size rather than one ever-growing one. */
private fun union(areas: List<Area>): Area? {
    var level = areas.filterNot(Area::isEmpty)
    while (level.size > 1) {
        level = level.chunked(2).map { pair -> pair[0].also { merged -> pair.getOrNull(1)?.let(merged::add) } }
    }
    return level.firstOrNull()
}

/** FOP's PDF graphics, plus a fill under a blend mode, which its own graphics state cannot express. */
private class BlendingPdfGraphics : PDFDocumentGraphics2D(true) {
    private val blends = HashMap<String, PDFGState>()

    fun fillBlended(shape: java.awt.Shape, colorArgb: Int, blendMode: String) {
        preparePainting()
        // FOP's own saveGraphicsState, which is package-private: the stream and the state it tracks.
        currentStream.write("q\n")
        paintingState.save()
        try {
            val blend = blends.getOrPut(blendMode) {
                BlendState(blendMode).also { pdfDoc.registerObject(it) }
            }
            resourceContext.addGState(blend)
            currentStream.write("/${blend.name} gs\n")
            // The colour's alpha goes in FOP's own state, which keeps the blend mode set above.
            color = java.awt.Color(colorArgb, true)
            fill(shape)
        } finally {
            currentStream.write("Q\n")
            paintingState.restore()
        }
    }
}

/** An ExtGState that sets only a blend mode, such as `Darken`. */
private class BlendState(private val mode: String) : PDFGState() {
    override fun toPDFString(): String = "<<\n/Type /ExtGState\n/BM /$mode\n>>"
    override fun contentEquals(other: PDFObject?): Boolean = other is BlendState && other.mode == mode
}
