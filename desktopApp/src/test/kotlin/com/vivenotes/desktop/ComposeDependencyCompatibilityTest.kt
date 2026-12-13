package com.vivenotes.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.jetbrains.skiko.hostId

class ComposeDependencyCompatibilityTest {
    @Test
    fun resolvedUiAndMaterialLibrariesMatchThePluginCatalog() {
        val catalog = File(System.getProperty("vivenotes.test.projectRoot"), "gradle/libs.versions.toml").readText()
        fun version(name: String) = Regex("(?m)^$name = \"([^\"]+)\"$")
            .find(catalog)!!.groupValues[1]

        for ((className, artifact, expected) in listOf(
            Triple("androidx.compose.ui.Modifier", "ui-desktop", version("composeMultiplatform")),
            Triple("androidx.compose.foundation.BackgroundKt", "foundation-desktop", version("composeMultiplatform")),
            Triple("androidx.compose.material3.MaterialTheme", "material3-desktop", version("material3")),
        )) {
            val jar = File(Class.forName(className).protectionDomain.codeSource.location.toURI())
            assertEquals("$artifact-$expected.jar", jar.name, "Resolved $className must match the catalog/plugin")
        }
    }

    @Test
    fun skikoBringsTheNativeLibraryForThisPlatformWithoutCurrentOs() {
        // compose.desktop.currentOs is deprecated; Compose's ui now depends on Skiko's runtime itself.
        val library = System.mapLibraryName("skiko-$hostId")
        assertNotNull(javaClass.classLoader.getResource(library), "$library is missing from the classpath")
    }
}
