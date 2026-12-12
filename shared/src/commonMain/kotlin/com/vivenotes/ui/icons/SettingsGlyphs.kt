package com.vivenotes.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/** The Settings glyphs from Android's RibbonGlyphs.kt, preserving its two-tone path splits. */
private fun settingsMaterialGlyph(name: String, neutral: List<androidx.compose.ui.graphics.vector.PathNode>,
    detail: List<androidx.compose.ui.graphics.vector.PathNode>, neutralColor: Color, accent: Color): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 960f, 960f).group(translationY = 960f) {
        addPath(neutral, fill = SolidColor(neutralColor))
        addPath(detail, fill = SolidColor(accent))
    }.build()

fun integratedGlyph(neutral: Color, accent: Color): ImageVector =
    settingsMaterialGlyph("Integrated", ChipBody, ChipCore, neutral, accent)

fun hardwareGlyph(neutral: Color, accent: Color): ImageVector =
    settingsMaterialGlyph("Hardware", KeyboardFrame, KeyboardKeys, neutral, accent)

fun aboutGlyph(neutral: Color, accent: Color): ImageVector =
    settingsMaterialGlyph("About", InfoRing, InfoMark, neutral, accent)

/** Android's Dictionary: the letter accented, because words are what the list holds; the book is neutral. */
fun dictionaryGlyph(neutral: Color, accent: Color): ImageVector =
    settingsMaterialGlyph("Dictionary", DictionaryBook, DictionaryLetter, neutral, accent)

/** Material Symbols Rounded `dictionary` in one colour, for menus. */
val DictionarySymbol: ImageVector by lazy { dictionaryGlyph(Color.Black, Color.Black) }

/**
 * `dictionary`'s open book and the ruled lines on its right page, without the letter or the
 * symbol's empty `M280-499Z`. Google's export reaches the first page with a relative moveto from the
 * letter, so it starts here with that point made absolute.
 */
private val DictionaryBook = addPathNodes(
    "M260-320q47 0 91.5 10.5T440-278v-394q-41-24-87-36t-93-12q-36 0-71.5 7T120-692v396q35-12 " +
        "69.5-18t70.5-6Zm260 42q44-21 88.5-31.5T700-320q36 0 70.5 6t69.5 18v-396q-33-14-68.5-21t" +
        "-71.5-7q-47 0-93 12t-87 36v394Z" +
        "M453.5-184.5Q441-188 430-194q-39-23-82-34.5T260-240q-42 0-82.5 11T100-198q-21 11-40.5-1T40" +
        "-234v-482q0-11 5.5-21T62-752q46-24 96-36t102-12q58 0 113.5 15T480-740q51-30 106.5-45T700-" +
        "800q52 0 102 12t96 36q11 5 16.5 15t5.5 21v482q0 23-19.5 35t-40.5 1q-37-20-77.5-31T700-240q" +
        "-45 0-88 11.5T530-194q-11 6-23.5 9.5T480-181q-14 0-26.5-3.5Z" +
        "M560-609q0-9 6.5-18.5T581-640q29-10 58-15t61-5q20 0 39.5 2.5T778-651q9 2 15.5 10t6.5 18q0 " +
        "17-11 25t-28 4q-14-3-29.5-4.5T700-600q-26 0-51 5t-48 13q-18 7-29.5-1T560-609Z" +
        "M560-389q0-9 6.5-18.5T581-420q29-10 58-15t61-5q20 0 39.5 2.5T778-431q9 2 15.5 10t6.5 18q0 " +
        "17-11 25t-28 4q-14-3-29.5-4.5T700-380q-26 0-51 4.5T601-363q-18 7-29.5-.5T560-389Z" +
        "M560-499q0-9 6.5-18.5T581-530q29-10 58-15t61-5q20 0 39.5 2.5T778-541q9 2 15.5 10t6.5 18q0 " +
        "17-11 25t-28 4q-14-3-29.5-4.5T700-490q-26 0-51 5t-48 13q-18 7-29.5-1T560-499Z",
)

/** The A on its left page. The counter's relative moveto is from the A's start, so they stay one string. */
private val DictionaryLetter = addPathNodes(
    "M228-457h104l19 53q2 6 7 9.5t12 3.5q11 0 17.5-9t2.5-19l-82-216q-2-6-7.5-10t-12.5-4h-16q-7 0-" +
        "12.5 4t-7.5 10l-82 216q-4 10 2.5 19t17.5 9q7 0 12.5-3.5T210-405l18-52Zm13-37 38-107h2l38 " +
        "107h-78Z",
)

/** Android's video preview card and play triangle. */
fun linkPreviewGlyph(neutral: Color, accent: Color): ImageVector =
    ImageVector.Builder("LinkPreview", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(addPathNodes("M3.2 5.6L20.8 5.6L20.8 18.4L3.2 18.4Z"),
            stroke = SolidColor(neutral), strokeLineWidth = 1.7f, strokeLineJoin = StrokeJoin.Round,
            strokeLineCap = StrokeCap.Round)
        addPath(addPathNodes("M10.1 8.6L15.6 12L10.1 15.4Z"), fill = SolidColor(accent))
    }.build()

private val ChipBody = addPathNodes(
    "M360,-160v-40h-80q-33 0-56.5-23.5T200-280v-80h-40q-17 0-28.5-11.5T120-400q0-17 " +
        "11.5-28.5T160-440h40v-80h-40q-17 0-28.5-11.5T120-560q0-17 " +
        "11.5-28.5T160-600h40v-80q0-33 23.5-56.5T280-760h80v-40q0-17 11.5-28.5T400-840q17 0 " +
        "28.5 11.5T440-800v40h80v-40q0-17 11.5-28.5T560-840q17 0 28.5 11.5T600-800v40h80q33 0" +
        " 56.5 23.5T760-680v80h40q17 0 28.5 11.5T840-560q0 17-11.5 28.5T800-520h-40v80h40q17 " +
        "0 28.5 11.5T840-400q0 17-11.5 28.5T800-360h-40v80q0 33-23.5 56.5T680-200h-80v40q0 " +
        "17-11.5 28.5T560-120q-17 0-28.5-11.5T520-160v-40h-80v40q0 17-11.5 28.5T400-120q-17 " +
        "0-28.5-11.5T360-160ZM680,-280v-400H280v400h400Z",
)

private val ChipCore = addPathNodes(
    "M360-400v-160q0-17 11.5-28.5T400-600h160q17 0 28.5 11.5T600-560v160q0 17-11.5 " +
        "28.5T560-360H400q-17 0-28.5-11.5T360-400ZM440,-440h80v-80h-80v80Z",
)

private val KeyboardFrame = addPathNodes(
    "M160-200q-33 0-56.5-23.5T80-280v-400q0-33 23.5-56.5T160-760h640q33 0 56.5 " +
        "23.5T880-680v400q0 33-23.5 56.5T800-200H160ZM160,-280h640v-400H160v400Z",
)

private val KeyboardKeys = addPathNodes(
    "M360,-320h240q17 0 28.5-11.5T640-360q0-17-11.5-28.5T600-400H360q-17 0-28.5 " +
        "11.5T320-360q0 17 11.5 28.5T360-320ZM268.5,-571.5Q280-583 280-600t-11.5-28.5Q257-640" +
        " 240-640t-28.5 11.5Q200-617 200-600t11.5 28.5Q223-560 " +
        "240-560t28.5-11.5ZM388.5,-571.5Q400-583 400-600t-11.5-28.5Q377-640 360-640t-28.5 " +
        "11.5Q320-617 320-600t11.5 28.5Q343-560 360-560t28.5-11.5ZM508.5,-571.5Q520-583 " +
        "520-600t-11.5-28.5Q497-640 480-640t-28.5 11.5Q440-617 440-600t11.5 28.5Q463-560 " +
        "480-560t28.5-11.5ZM628.5,-571.5Q640-583 640-600t-11.5-28.5Q617-640 600-640t-28.5 " +
        "11.5Q560-617 560-600t11.5 28.5Q583-560 600-560t28.5-11.5ZM748.5,-571.5Q760-583 " +
        "760-600t-11.5-28.5Q737-640 720-640t-28.5 11.5Q680-617 680-600t11.5 28.5Q703-560 " +
        "720-560t28.5-11.5ZM268.5,-451.5Q280-463 280-480t-11.5-28.5Q257-520 240-520t-28.5 " +
        "11.5Q200-497 200-480t11.5 28.5Q223-440 240-440t28.5-11.5ZM388.5,-451.5Q400-463 " +
        "400-480t-11.5-28.5Q377-520 360-520t-28.5 11.5Q320-497 320-480t11.5 28.5Q343-440 " +
        "360-440t28.5-11.5ZM508.5,-451.5Q520-463 520-480t-11.5-28.5Q497-520 480-520t-28.5 " +
        "11.5Q440-497 440-480t11.5 28.5Q463-440 480-440t28.5-11.5ZM628.5,-451.5Q640-463 " +
        "640-480t-11.5-28.5Q617-520 600-520t-28.5 11.5Q560-497 560-480t11.5 28.5Q583-440 " +
        "600-440t28.5-11.5ZM748.5,-451.5Q760-463 760-480t-11.5-28.5Q737-520 720-520t-28.5 " +
        "11.5Q680-497 680-480t11.5 28.5Q703-440 720-440t28.5-11.5Z",
)

private val InfoRing = addPathNodes(
    "M480,-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 " +
        "127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 " +
        "156T763-197q-54 54-127 85.5T480-80ZM480,-160q134 0 " +
        "227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Z",
)

private val InfoMark = addPathNodes(
    "M480-280q17 0 28.5-11.5T520-320v-160q0-17-11.5-28.5T480-520q-17 0-28.5 " +
        "11.5T440-480v160q0 17 11.5 28.5T480-280ZM480,-600q17 0 " +
        "28.5-11.5T520-640q0-17-11.5-28.5T480-680q-17 0-28.5 11.5T440-640q0 17 11.5 " +
        "28.5T480-600Z",
)
