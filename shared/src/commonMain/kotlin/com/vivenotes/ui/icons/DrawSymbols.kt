package com.vivenotes.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/** Drawing tool artwork: Material Symbols Rounded, and Fluent UI's eraser and calligraphy pen. */
object DrawSymbols {
    val Select: ImageVector by lazy {
        ImageVector.Builder("Select", 24.dp, 24.dp, 960f, 960f).apply {
            addPath(addPathNodes(
                "M320,550L399,440L569,440L320,244L320,550ZM606,855Q583,866 560,857.5Q537,849 526,826L406,568L313,698Q296,7" +
                "22 268,713Q240,704 240,675L240,162Q240,137 262.5,126Q285,115 305,131L709,449Q732,466 722.5,493Q713,520 68" +
                "4,520L516,520L635,775Q646,798 637.5,821Q629,844 606,855Z"
            ), fill = SolidColor(Color.Black))
        }.build()
    }

    val Lasso: ImageVector by lazy {
        ImageVector.Builder("Lasso", 24.dp, 24.dp, 960f, 960f).apply {
            group(translationY = 960f) {
                addPath(addPathNodes(
                    "M479-82q-35 0-69.5-5.5T343-106q-12-4-19.5-14t-7.5-24q0-17 11.5-28.5T356-184l14 2q27 9 53.5 14.5T479-162q1" +
                    "7 0 28.5 11.5T519-122q0 17-11.5 28.5T479-82Zm160-40q-17 0-28.5-11.5T599-162v-160q0-17 11.5-28.5T639-362h1" +
                    "60q17 0 28.5 11.5T839-322q0 17-11.5 28.5T799-282h-64l84 84q11 11 11.5 27.5T819-142q-11 11-28 11t-28-11l-8" +
                    "4-84v64q0 17-11.5 28.5T639-122Zm-414-66q-8 0-15.5-3.5T197-200q-33-32-57-70t-39-81q-2-4-2-14 0-17 11.5-28." +
                    "5T139-405q14 0 24 8t14 20q12 35 31 65t45 56q5 5 8.5 12.5T265-228q0 17-11.5 28.5T225-188Zm614-254q-17 0-28" +
                    ".5-11.5T799-482q0-29-5.5-55.5T779-591q-2-4-2-14 0-17 11.5-28.5T817-645q14 0 24 7.5t14 19.5q13 32 18.5 66." +
                    "5T879-482q0 17-11.5 28.5T839-442Zm-718-38q-17 0-28.5-11.5T81-520v-7q6-45 21-88t39-81q5-8 14-13.5t20-5.5q1" +
                    "7 0 28.5 11.5T215-675q0 6-2 12t-5 11q-20 31-31 65.5T161-516q-2 15-13 25.5T121-480Zm612-216q-8 0-15.5-3.5T" +
                    "705-708q-26-26-56-45t-65-31q-12-4-20-14t-8-24q0-17 11.5-28.5T596-862l14 2q43 15 81 39t70 57q5 5 8.5 12.5T" +
                    "773-736q0 17-11.5 28.5T733-696Zm-447-50q-17 0-28.5-11.5T246-786q0-11 5.5-20t13.5-14q38-24 81-39t88-21h7q1" +
                    "7 0 28.5 11.5T481-840q0 16-10.5 27T445-800q-36 5-70.5 16T309-753q-5 3-11 5t-12 2Z"
                ), fill = SolidColor(Color.Black))
            }
        }.build()
    }

    val Pen: ImageVector by lazy {
        ImageVector.Builder("Pen", 24.dp, 24.dp, 960f, 960f).apply {
            group(translationY = 960f) {
                addPath(addPathNodes(
                    "M160-120l22-65q8-25 29-40t47-15h444q26,0 47,15t29,40l22,65H160Zm80-200 200-520h80l200,520H240Zm116-80h248" +
                    "L480-721 356-400Zm0,0h248-248Z"
                ), fill = SolidColor(Color.Black))
            }
        }.build()
    }

    val PenTip: ImageVector by lazy {
        ImageVector.Builder("Pen tip", 24.dp, 24.dp, 960f, 960f).apply {
            group(translationY = 960f) {
                addPath(addPathNodes("M356-400h248L480-721 356-400Z"), fill = SolidColor(Color.Black))
            }
        }.build()
    }

    val Highlighter: ImageVector by lazy {
        ImageVector.Builder("Highlighter", 24.dp, 24.dp, 960f, 960f).apply {
            group(translationY = 960f) {
                addPath(addPathNodes(
                    "M320-320q-17 0-28.5-11.5T280-360v-400q0-33 23.5-56.5T360-840q9 0 18 2t17 6l240 119q20 10 32.5 29.5T680-64" +
                    "1v281q0 17-11.5 28.5T640-320H320Zm40-80h240v-241L360-760v360Zm0 0h240-240ZM215-120q-20 0-32.5-16.5T177-17" +
                    "3l5-12q8-25 29-40t47-15h444q26 0 47 15t29 40l5 12q7 20-5.5 36.5T745-120H215Z"
                ), fill = SolidColor(Color.Black))
            }
        }.build()
    }

    val HighlighterTip: ImageVector by lazy {
        ImageVector.Builder("Highlighter tip", 24.dp, 24.dp, 960f, 960f).apply {
            group(translationY = 960f) {
                addPath(addPathNodes("M360-400h240v-241L360-760v360Z"), fill = SolidColor(Color.Black))
            }
        }.build()
    }

    /** Fluent UI System Icons `ic_fluent_eraser_24_regular`; see LICENSES/FluentUI-System-Icons-MIT.txt. */
    val Eraser: ImageVector by lazy {
        ImageVector.Builder("Eraser", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(addPathNodes(
                "M15.8697 2.66878L20.8382 7.6373C21.7169 8.51598 21.7169 9.9406 20.8382 10.8193L12.1564 19.4998L18.2543 19.5C18.634 19.5 18.9478 19.7821 18.9975 20.1482L19.0043 20.25C19.0043 20.6297 18.7222 20.9435 18.3561 20.9931L18.2543 21L9.84431 21.0012C9.2281 21.0348 8.6007 20.8163 8.12998 20.3456L3.16145 15.377C2.28277 14.4984 2.28277 13.0737 3.16145 12.1951L12.6877 2.66878C13.5664 1.7901 14.991 1.7901 15.8697 2.66878ZM5.70844 11.7678L4.22211 13.2557C3.92922 13.5486 3.92922 14.0235 4.22211 14.3164L9.19064 19.2849C9.33708 19.4314 9.52903 19.5046 9.72097 19.5046L9.74985 19.5L9.78834 19.5016C9.95725 19.4864 10.122 19.4142 10.2513 19.2849L11.7374 17.7978L5.70844 11.7678ZM13.7484 3.72944L6.76944 10.7068L12.7984 16.7368L19.7776 9.75862C20.0705 9.46573 20.0705 8.99085 19.7776 8.69796L14.8091 3.72944C14.5162 3.43654 14.0413 3.43654 13.7484 3.72944Z"
            ), fill = SolidColor(Color.Black))
        }.build()
    }

    /**
     * Fluent UI System Icons `calligraphy_pen_24_filled`, path data verbatim, nib down as Fluent draws
     * it (the Android app's `ic_fluent_calligraphy_pen`, 591f742); see
     * LICENSES/FluentUI-System-Icons-MIT.txt.
     */
    val CalligraphyPen: ImageVector by lazy { calligraphyPen("Calligraphy pen", rotation = 0f) }

    /** [CalligraphyPen] turned nib up, the way the Draw ribbon holds its pens ([Pen] points up). */
    val CalligraphyPenUp: ImageVector by lazy { calligraphyPen("Calligraphy pen, nib up", rotation = 180f) }

    private fun calligraphyPen(name: String, rotation: Float): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            group(rotate = rotation, pivotX = 12f, pivotY = 12f) {
                addPath(addPathNodes(
                    "M7.5 2.75C7.5 2.33579 7.16421 2 6.75 2C6.33579 2 6 2.33579 6 2.75V5.75C6 6.64648 6.67409 7.38552 " +
                    "7.54305 7.48789L6.52732 9.99292C6.11943 10.9988 6.16369 12.1753 6.64554 13.1355L10.6354 21.0866C10.7846 " +
                    "21.384 10.9988 21.621 11.25 21.7791V12.2993C10.8016 12.04 10.5 11.5552 10.5 11C10.5 10.1716 11.1716 9.5 " +
                    "12 9.5C12.8284 9.5 13.5 10.1716 13.5 11C13.5 11.5552 13.1984 12.04 12.75 12.2993V21.7791C13.0012 21.621 " +
                    "13.2154 21.384 13.3646 21.0866L17.3545 13.1355C17.8363 12.1753 17.8806 10.9988 17.4727 9.99292L16.4569 " +
                    "7.48789C17.3259 7.38552 18 6.64648 18 5.75V2.75C18 2.33579 17.6642 2 17.25 2C16.8358 2 16.5 2.33579 16.5 " +
                    "2.75V5.75C16.5 5.88807 16.3881 6 16.25 6H7.75C7.61193 6 7.5 5.88807 7.5 5.75V2.75Z"
                ), fill = SolidColor(Color.Black))
            }
        }.build()

    val Shape: ImageVector by lazy {
        ImageVector.Builder("Shape", 24.dp, 24.dp, 960f, 960f).apply {
            group(translationY = 960f) {
                addPath(addPathNodes(
                    "m297-581 149-243q6-10 15-14.5t19-4.5q10 0 19 4.5t15 14.5l149 243q6 10 6 21t-5 20q-5 9-14 14.5t-21 5.5H331" +
                    "q-12 0-21-5.5T296-540q-5-9-5-20t6-21ZM700-80q-75 0-127.5-52.5T520-260q0-75 52.5-127.5T700-440q75 0 127.5 " +
                    "52.5T880-260q0 75-52.5 127.5T700-80Zm-580-60v-240q0-17 11.5-28.5T160-420h240q17 0 28.5 11.5T440-380v240q0" +
                    " 17-11.5 28.5T400-100H160q-17 0-28.5-11.5T120-140Zm580-20q42 0 71-29t29-71q0-42-29-71t-71-29q-42 0-71 29t" +
                    "-29 71q0 42 29 71t71 29Zm-500-20h160v-160H200v160Zm202-420h156l-78-126-78 126Zm78 0ZM360-340Zm340 80Z"
                ), fill = SolidColor(Color.Black))
            }
        }.build()
    }

    val Ruler: ImageVector by lazy {
        ImageVector.Builder("Ruler", 24.dp, 24.dp, 960f, 960f).apply {
            addPath(addPathNodes(
                "M160,720Q127,720 103.5,696.5Q80,673 80,640L80,320Q80,287 103.5,263.5Q127,240 160,240L800,240Q833,240 856." +
                "5,263.5Q880,287 880,320L880,640Q880,673 856.5,696.5Q833,720 800,720L160,720ZM160,640L800,640Q800,640 800," +
                "640Q800,640 800,640L800,320Q800,320 800,320Q800,320 800,320L680,320L680,440Q680,457 668.5,468.5Q657,480 6" +
                "40,480Q623,480 611.5,468.5Q600,457 600,440L600,320L520,320L520,440Q520,457 508.5,468.5Q497,480 480,480Q46" +
                "3,480 451.5,468.5Q440,457 440,440L440,320L360,320L360,440Q360,457 348.5,468.5Q337,480 320,480Q303,480 291" +
                ".5,468.5Q280,457 280,440L280,320L160,320Q160,320 160,320Q160,320 160,320L160,640Q160,640 160,640Q160,640 " +
                "160,640ZM320,480L320,480L320,480L320,480ZM480,480L480,480L480,480L480,480ZM640,480L640,480L640,480L640,48" +
                "0ZM480,480Q480,480 480,480Q480,480 480,480L480,480Q480,480 480,480Q480,480 480,480L480,480L480,480L480,48" +
                "0L480,480L480,480L480,480L480,480L480,480L480,480L480,480L480,480L480,480L480,480Q480,480 480,480Q480,480" +
                " 480,480L480,480Q480,480 480,480Q480,480 480,480Z"
            ), fill = SolidColor(Color.Black))
        }.build()
    }


    val Table: ImageVector by lazy { ImageVector.Builder("Table", 24.dp, 24.dp, 960f, 960f).apply {
        group(translationY = 960f) { addPath(addPathNodes("M200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm240-240H200v160h240v-160Zm80 0v160h240v-160H520Zm-80-80v-160H200v160h240Zm80 0h240v-160H520v160ZM200-680h560v-80H200v80Z"), fill = SolidColor(Color.Black)) }
    }.build() }

    val Calculator: ImageVector by lazy { ImageVector.Builder("Calculator", 24.dp, 24.dp, 960f, 960f).apply {
        addPath(addPathNodes("M320,640L320,690Q320,703 328.5,711.5Q337,720 350,720Q363,720 371.5,711.5Q380,703 380,690L380,640L430,640Q443,640 451.5,631.5Q460,623 460,610Q460,597 451.5,588.5Q443,580 430,580L380,580L380,530Q380,517 371.5,508.5Q363,500 350,500Q337,500 328.5,508.5Q320,517 320,530L320,580L270,580Q257,580 248.5,588.5Q240,597 240,610Q240,623 248.5,631.5Q257,640 270,640L320,640ZM550,690L690,690Q703,690 711.5,681.5Q720,673 720,660Q720,647 711.5,638.5Q703,630 690,630L550,630Q537,630 528.5,638.5Q520,647 520,660Q520,673 528.5,681.5Q537,690 550,690ZM550,590L690,590Q703,590 711.5,581.5Q720,573 720,560Q720,547 711.5,538.5Q703,530 690,530L550,530Q537,530 528.5,538.5Q520,547 520,560Q520,573 528.5,581.5Q537,590 550,590ZM620,382L655,417Q664,426 676,426Q688,426 697,417Q705,409 705.5,396.5Q706,384 698,375L662,338L697,303Q706,294 706,282Q706,270 697,261Q688,252 676,252Q664,252 655,261L620,296L585,261Q576,252 564,252Q552,252 543,261Q534,270 534,282Q534,294 543,303L578,338L542,375Q534,384 534,396Q534,408 543,417Q552,426 564,426Q576,426 585,417L620,382ZM280,368L420,368Q433,368 441.5,359.5Q450,351 450,338Q450,325 441.5,316.5Q433,308 420,308L280,308Q267,308 258.5,316.5Q250,325 250,338Q250,351 258.5,359.5Q267,368 280,368ZM200,840Q167,840 143.5,816.5Q120,793 120,760L120,200Q120,167 143.5,143.5Q167,120 200,120L760,120Q793,120 816.5,143.5Q840,167 840,200L840,760Q840,793 816.5,816.5Q793,840 760,840L200,840ZM200,760L760,760Q760,760 760,760Q760,760 760,760L760,200Q760,200 760,200Q760,200 760,200L200,200Q200,200 200,200Q200,200 200,200L200,760Q200,760 200,760Q200,760 200,760ZM200,200L200,200Q200,200 200,200Q200,200 200,200L200,760Q200,760 200,760Q200,760 200,760L200,760Q200,760 200,760Q200,760 200,760L200,200Q200,200 200,200Q200,200 200,200Z"), fill = SolidColor(Color.Black))
    }.build() }

    val InsertSpace: ImageVector by lazy { ImageVector.Builder("InsertSpace", 24.dp, 24.dp, 960f, 960f).apply {
        addPath(addPathNodes("M200,880Q183,880 171.5,868.5Q160,857 160,840Q160,823 171.5,811.5Q183,800 200,800L760,800Q777,800 788.5,811.5Q800,823 800,840Q800,857 788.5,868.5Q777,880 760,880L200,880ZM465,740.5Q458,738 452,732L348,628Q337,617 336.5,600.5Q336,584 348,572Q359,561 375.5,560.5Q392,560 404,571L440,606L440,354L404,389Q393,400 376.5,400Q360,400 348,388Q337,377 337,360Q337,343 348,332L452,228Q458,222 465,219.5Q472,217 480,217Q488,217 495,219.5Q502,222 508,228L612,332Q623,343 623.5,359.5Q624,376 612,388Q601,399 584.5,399.5Q568,400 556,389L520,354L520,606L556,571Q567,560 583.5,560Q600,560 612,572Q623,583 623,600Q623,617 612,628L508,732Q502,738 495,740.5Q488,743 480,743Q472,743 465,740.5ZM200,160Q183,160 171.5,148.5Q160,137 160,120Q160,103 171.5,91.5Q183,80 200,80L760,80Q777,80 788.5,91.5Q800,103 800,120Q800,137 788.5,148.5Q777,160 760,160L200,160Z"), fill = SolidColor(Color.Black))
    }.build() }
    /** Android's `ms_rounded_stylus_laser_pointer`: the laser pointer tool. */
    val StylusLaserPointer: ImageVector by lazy {
        ImageVector.Builder("StylusLaserPointer", 24.dp, 24.dp, 960f, 960f).apply {
            group(translationY = 960f) {
                addPath(addPathNodes(
                    "M275-115q-35-35-35-85t35-85q35-35 85-35t85 35q35 35 35 85t-35 85q-35 35-85 35t-85-35Zm264-104q-6-55-41-97t-87-57l106-107H236q-32 0-54-22t-22-54q0-20 10.5-37.5T198-622l486-291q18-11 38-5.5t31 23.5q11 18 5.5 37.5T736-827L360-600h364q32 0 54 22t22 54q0 18-4.5 35.5T778-458L539-219Z"
                ), fill = SolidColor(Color.Black))
            }
        }.build()
    }
}
