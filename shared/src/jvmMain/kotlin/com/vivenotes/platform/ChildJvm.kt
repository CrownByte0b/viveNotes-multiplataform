package com.vivenotes.platform

import java.io.File
import java.net.URLClassLoader

/**
 * A JVM of the app's own, for work that must not share this process's fate: the search workers,
 * and the graphics card's self-test, where a driver that crashes or hangs takes only the child down.
 */
internal object ChildJvm {
    /**
     * The command that runs [main]'s `main` with [arguments], on this JVM's own `java` and
     * classpath, with the JVM [options] given besides.
     */
    fun command(main: Class<*>, maxHeap: String, arguments: List<String> = emptyList(), options: List<String> = emptyList()): List<String> =
        listOf(java().absolutePath, "-Xmx$maxHeap", "--enable-native-access=ALL-UNNAMED",
            "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8") + options + listOf("-cp", classpath(), main.name) + arguments

    fun java(): File = File(System.getProperty("java.home"), if (runsOnWindows) "bin/java.exe" else "bin/java")

    fun classpath(): String {
        val inherited = System.getProperty("java.class.path").split(File.pathSeparator)
        // Gradle tests load the application through a child URLClassLoader; installed apps use
        // the regular application classpath. Include both without relying on Gradle paths.
        val loaded = generateSequence(ChildJvm::class.java.classLoader) { it.parent }
            .filterIsInstance<URLClassLoader>().flatMap { it.urLs.asSequence() }
            .filter { it.protocol == "file" }.map { File(it.toURI()).absolutePath }.toList()
        return (inherited + loaded).distinct().joinToString(File.pathSeparator)
    }
}
