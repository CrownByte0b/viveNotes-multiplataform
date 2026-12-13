package com.vivenotes.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/** Material Symbols Rounded from the Android app for the desktop header bar, and the canvas's drop pill. */
object ShellSymbols {
    /**
     * Not a Google symbol: Fluent's edit_lock, 24 regular (MIT), path data verbatim, as Android's
     * `ic_fluent_edit_lock.xml`. The header's read mode toggle while read mode is on.
     */
    val EditLock: ImageVector by lazy {
        ImageVector.Builder("EditLock", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(addPathNodes("M15.8911 3.04825C17.2885 1.65064 19.5543 1.65058 20.9519 3.0481C22.3493 4.4455 22.3493 6.71112 20.952 8.10861L19.1489 9.91196C18.6576 9.64906 18.0962 9.5 17.5 9.5C17.4796 9.5 17.4593 9.50017 17.4391 9.50052L17.9394 9.00018L15 6.06084L5.00175 16.0603C4.79168 16.2704 4.64402 16.5346 4.57521 16.8237L3.76191 20.2395L7.17755 19.4263C7.46668 19.3574 7.73104 19.2097 7.94119 18.9995L12.0836 14.8567C12.029 15.0619 12 15.2776 12 15.5V17.0617L9.00191 20.0601C8.59546 20.4666 8.08418 20.7523 7.52498 20.8855L2.92373 21.981C2.67037 22.0413 2.40385 21.9659 2.21968 21.7817C2.03552 21.5976 1.96009 21.3311 2.02041 21.0777L3.116 16.4762C3.2491 15.9172 3.5347 15.4061 3.94103 14.9997L15.8911 3.04825ZM19.8912 4.10876C19.0795 3.29705 17.7634 3.29709 16.9518 4.10884L16.0606 5.00012L19 7.93946L19.8913 7.04801C20.7029 6.23632 20.7028 4.9204 19.8912 4.10876ZM15 14V13C15 11.6193 16.1193 10.5 17.5 10.5C18.8807 10.5 20 11.6193 20 13V14H20.5C21.3284 14 22 14.6716 22 15.5V20.5C22 21.3284 21.3284 22 20.5 22H14.5C13.6716 22 13 21.3284 13 20.5V15.5C13 14.6716 13.6716 14 14.5 14H15ZM16.5 13V14H18.5V13C18.5 12.4477 18.0523 12 17.5 12C16.9477 12 16.5 12.4477 16.5 13ZM18.5 18C18.5 17.4477 18.0523 17 17.5 17C16.9477 17 16.5 17.4477 16.5 18C16.5 18.5523 16.9477 19 17.5 19C18.0523 19 18.5 18.5523 18.5 18Z"), fill = SolidColor(Color.Black))
        }.build()
    }

    /**
     * Not a Google symbol: Fluent's edit_person, 24 regular (MIT), path data verbatim, as Android's
     * `ic_fluent_edit_person.xml`. The header's read mode toggle while the page is editable.
     */
    val EditPerson: ImageVector by lazy {
        ImageVector.Builder("EditPerson", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(addPathNodes("M20.9519 3.0481C19.5543 1.65058 17.2885 1.65064 15.8911 3.04825L3.94103 14.9997C3.5347 15.4061 3.2491 15.9172 3.116 16.4762L2.02041 21.0777C1.96009 21.3311 2.03552 21.5976 2.21968 21.7817C2.40385 21.9659 2.67037 22.0413 2.92373 21.981L7.52498 20.8855C8.08418 20.7523 8.59546 20.4666 9.00191 20.0601L14.2528 14.8086C14.0898 14.4043 14 13.9626 14 13.5C14 13.2907 14.0184 13.0856 14.0536 12.8864L7.94119 18.9995C7.73104 19.2097 7.46668 19.3574 7.17755 19.4263L3.76191 20.2395L4.57521 16.8237C4.64402 16.5346 4.79168 16.2704 5.00175 16.0603L15 6.06084L17.9394 9.00018L16.886 10.0537C17.0853 10.0184 17.2905 10 17.5 10C17.9625 10 18.4041 10.0897 18.8082 10.2527L20.952 8.10861C22.3493 6.71112 22.3493 4.4455 20.9519 3.0481ZM16.9518 4.10884C17.7634 3.29709 19.0795 3.29705 19.8912 4.10876C20.7028 4.9204 20.7029 6.23632 19.8913 7.04801L19 7.93946L16.0606 5.00012L16.9518 4.10884ZM20 13.5C20 14.8807 18.8807 16 17.5 16C16.1193 16 15 14.8807 15 13.5C15 12.1193 16.1193 11 17.5 11C18.8807 11 20 12.1193 20 13.5ZM22 18.875C22 20.4315 20.7143 22 17.5 22C14.2857 22 13 20.4374 13 18.875V18.772C13 17.7929 13.7937 17 14.7727 17H20.2273C21.2063 17 22 17.793 22 18.772V18.875Z"), fill = SolidColor(Color.Black))
        }.build()
    }

    val Search: ImageVector by lazy {
        ImageVector.Builder("Search", 24.dp, 24.dp, 960f, 960f).group(translationY = 960f) {
            addPath(addPathNodes("M380-320q-109 0-184.5-75.5T120-580q0-109 75.5-184.5T380-840q109 0 184.5 75.5T640-580q0 44-14 83t-38 69l224 224q11 11 11 28t-11 28q-11 11-28 11t-28-11L532-372q-30 24-69 38t-83 14Zm0-80q75 0 127.5-52.5T560-580q0-75-52.5-127.5T380-760q-75 0-127.5 52.5T200-580q0 75 52.5 127.5T380-400Z"), fill = SolidColor(Color.Black))
        }.build()
    }

    val AccountCircle: ImageVector by lazy {
        ImageVector.Builder("AccountCircle", 24.dp, 24.dp, 960f, 960f).group(translationY = 960f) {
            addPath(addPathNodes("M234-276q51-39 114-61.5T480-360q69 0 132 22.5T726-276q35-41 54.5-93T800-480q0-133-93.5-226.5T480-800q-133 0-226.5 93.5T160-480q0 59 19.5 111t54.5 93Zm246-164q-59 0-99.5-40.5T340-580q0-59 40.5-99.5T480-720q59 0 99.5 40.5T620-580q0 59-40.5 99.5T480-440Zm0 360q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q53 0 100-15.5t86-44.5q-39-29-86-44.5T480-280q-53 0-100 15.5T294-220q39 29 86 44.5T480-160Zm0-360q26 0 43-17t17-43q0-26-17-43t-43-17q-26 0-43 17t-17 43q0 26 17 43t43 17Zm0-60Zm0 360Z"), fill = SolidColor(Color.Black))
        }.build()
    }
    val Menu: ImageVector by lazy {
        ImageVector.Builder("Menu", 24.dp, 24.dp, 960f, 960f).group(translationY = 960f) {
            addPath(addPathNodes("M160-240q-17 0-28.5-11.5T120-280q0-17 11.5-28.5T160-320h640q17 0 28.5 11.5T840-280q0 17-11.5 28.5T800-240H160Zm0-200q-17 0-28.5-11.5T120-480q0-17 11.5-28.5T160-520h640q17 0 28.5 11.5T840-480q0 17-11.5 28.5T800-440H160Zm0-200q-17 0-28.5-11.5T120-680q0-17 11.5-28.5T160-720h640q17 0 28.5 11.5T840-680q0 17-11.5 28.5T800-640H160Z"), fill = SolidColor(Color.Black))
        }.build()
    }

    val MenuOpen: ImageVector by lazy {
        ImageVector.Builder("MenuOpen", 24.dp, 24.dp, 960f, 960f).group(translationY = 960f) {
            addPath(addPathNodes("M160-240q-17 0-28.5-11.5T120-280q0-17 11.5-28.5T160-320h440q17 0 28.5 11.5T640-280q0 17-11.5 28.5T600-240H160Zm596-68L612-452q-12-12-12-28t12-28l144-144q11-11 28-11t28 11q11 11 11 28t-11 28L696-480l116 116q11 11 11 28t-11 28q-11 11-28 11t-28-11ZM160-440q-17 0-28.5-11.5T120-480q0-17 11.5-28.5T160-520h320q17 0 28.5 11.5T520-480q0 17-11.5 28.5T480-440H160Zm0-200q-17 0-28.5-11.5T120-680q0-17 11.5-28.5T160-720h440q17 0 28.5 11.5T640-680q0 17-11.5 28.5T600-640H160Z"), fill = SolidColor(Color.Black))
        }.build()
    }

    /** Google's Material Symbols Rounded `download`: what the canvas shows while files are dragged over it. */
    val Download: ImageVector by lazy {
        ImageVector.Builder("Download", 24.dp, 24.dp, 960f, 960f).group(translationY = 960f) {
            addPath(addPathNodes("M480-337q-8 0-15-2.5t-13-8.5L308-492q-12-12-11.5-28t11.5-28q12-12 28.5-12.5T365-549l75 75v-286q0-17 11.5-28.5T480-800q17 0 28.5 11.5T520-760v286l75-75q12-12 28.5-11.5T652-548q11 12 11.5 28T652-492L508-348q-6 6-13 8.5t-15 2.5ZM240-160q-33 0-56.5-23.5T160-240v-80q0-17 11.5-28.5T200-360q17 0 28.5 11.5T240-320v80h480v-80q0-17 11.5-28.5T760-360q17 0 28.5 11.5T800-320v80q0 33-23.5 56.5T720-160H240Z"), fill = SolidColor(Color.Black))
        }.build()
    }

    val Undo: ImageVector by lazy {
        ImageVector.Builder("Undo", 24.dp, 24.dp, 960f, 960f, autoMirror = true)
            .group(translationY = 960f) {
                addPath(addPathNodes("M320-200q-17 0-28.5-11.5T280-240q0-17 11.5-28.5T320-280h244q63 0 109.5-40T720-420q0-60-46.5-100T564-560H312l76 76q11 11 11 28t-11 28q-11 11-28 11t-28-11L188-572q-6-6-8.5-13t-2.5-15q0-8 2.5-15t8.5-13l144-144q11-11 28-11t28 11q11 11 11 28t-11 28l-76 76h252q97 0 166.5 63T800-420q0 94-69.5 157T564-200H320Z"), fill = SolidColor(Color.Black))
            }.build()
    }

    val Redo: ImageVector by lazy {
        ImageVector.Builder("Redo", 24.dp, 24.dp, 960f, 960f, autoMirror = true)
            .group(translationY = 960f) {
                addPath(addPathNodes("M648-560H396q-63 0-109.5 40T240-420q0 60 46.5 100T396-280h244q17 0 28.5 11.5T680-240q0 17-11.5 28.5T640-200H396q-97 0-166.5-63T160-420q0-94 69.5-157T396-640h252l-76-76q-11-11-11-28t11-28q11-11 28-11t28 11l144 144q6 6 8.5 13t2.5 15q0 8-2.5 15t-8.5 13L628-428q-11 11-28 11t-28-11q-11-11-11-28t11-28l76-76Z"), fill = SolidColor(Color.Black))
            }.build()
    }
}
