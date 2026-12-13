import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

abstract class PrepareWindowsResources : DefaultTask() {
    @get:Input abstract val uvUrl: Property<String>
    @get:Input abstract val uvSha256: Property<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val notices: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val jars: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val output = outputDirectory.get().asFile.resolve("windows-x64")
        output.deleteRecursively()
        val archive = temporaryDir.resolve("uv.zip")
        URI(uvUrl.get()).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 60_000
        }.getInputStream().use { source -> archive.outputStream().use(source::copyTo) }
        val hash = MessageDigest.getInstance("SHA-256").digest(archive.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(hash == uvSha256.get()) { "SHA-256 mismatch for Windows uv archive" }
        output.resolve("bin").mkdirs()
        ZipFile(archive).use { zip ->
            val uv = checkNotNull(zip.getEntry("uv.exe")) { "Windows uv archive lacks uv.exe" }
            zip.getInputStream(uv).use { source -> output.resolve("bin/uv.exe").outputStream().use(source::copyTo) }
        }
        val licenses = output.resolve("licenses").apply { mkdirs() }
        notices.files.forEach { it.copyTo(licenses.resolve(it.name), overwrite = true) }
        val noticeIndex = mutableListOf("file\tjar-sha256\tjar\tentry")
        val inventory = jars.files.sortedBy { it.name }.map { jar ->
            val digest = MessageDigest.getInstance("SHA-256").digest(jar.readBytes())
                .joinToString("") { "%02x".format(it) }
            ZipFile(jar).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory }.forEach { entry ->
                    val name = entry.name.replace('\\', '/')
                    if (name.split('/').none { it == ".." || ':' in it } && !name.startsWith('/') &&
                        Regex("(^|/)(license|notice|copying|copyright)([./_-]|$)", RegexOption.IGNORE_CASE).containsMatchIn(name)) {
                        // WiX still opens inputs through MAX_PATH-limited APIs. Keep installed
                        // filenames short; the index retains the original jar and notice path.
                        val entryId = MessageDigest.getInstance("SHA-256").digest(name.toByteArray())
                            .take(8).joinToString("") { "%02x".format(it) }
                        val relative = "dependencies/${digest.take(16)}/$entryId.txt"
                        val target = licenses.resolve(relative)
                        target.parentFile.mkdirs()
                        zip.getInputStream(entry).use { source -> target.outputStream().use(source::copyTo) }
                        noticeIndex += "$relative\t$digest\t${jar.name}\t$name"
                    }
                }
            }
            "$digest  ${jar.name}"
        }
        licenses.resolve("SHA256SUMS").writeText(inventory.joinToString("\n", postfix = "\n"))
        licenses.resolve("NOTICES.tsv").writeText(noticeIndex.joinToString("\n", postfix = "\n"))
    }
}

abstract class BuildWaylandEgl : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirectory: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.NONE)
    abstract val jniHeaders: DirectoryProperty
    @get:Input abstract val architecture: Property<String>
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction fun compile() {
        val source = sourceDirectory.get().asFile
        val target = outputDirectory.get().asFile.resolve("native/linux-${architecture.get()}").apply { mkdirs() }
        val headers = jniHeaders.get().asFile
        fun command(vararg arguments: String) {
            val process = ProcessBuilder(*arguments).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "Wayland EGL build failed: ${arguments.first()}\n$output" }
        }
        val protocol = source.resolve("viewporter.xml").absolutePath
        command("wayland-scanner", "client-header", protocol, temporaryDir.resolve("viewporter-client-protocol.h").absolutePath)
        command("wayland-scanner", "private-code", protocol, temporaryDir.resolve("viewporter-protocol.c").absolutePath)
        command("cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-fPIC", "-shared", "-Wl,-z,defs",
            "-I${headers.absolutePath}", "-I${headers.resolve("linux").absolutePath}", "-I${temporaryDir.absolutePath}",
            source.resolve("wayland_egl.c").absolutePath, temporaryDir.resolve("viewporter-protocol.c").absolutePath,
            "-o", target.resolve("libvive_wayland_egl.so").absolutePath, "-lEGL", "-lwayland-client", "-lwayland-egl")
    }
}

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget(libs.versions.jvmTarget.get())
        freeCompilerArgs.add("-Xjdk-release=${libs.versions.jvmTarget.get()}")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = libs.versions.jvmTarget.get().toInt()
}

dependencies {
    implementation(project(":shared"))

    // In place of the deprecated compose.desktop.currentOs (Compose 1.13); ui brings Skiko's natives.
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.kotlinx.coroutinesSwing)
    implementation(libs.kotlinx.serialization.json)
    val byteinkVersion = providers.gradleProperty("byteinkVersion").orElse("0.2.2").get()
    implementation("com.vivenotes.byteink:byteink-compose:$byteinkVersion")

    implementation(libs.compose.uiToolingPreview)

    testImplementation(libs.kotlin.testJunit)
    testImplementation(libs.junit)
    testImplementation(libs.compose.uiTest)
}

val buildWaylandEgl = tasks.register<BuildWaylandEgl>("buildWaylandEgl") {
    group = "build"
    description = "Build the native Wayland EGL presentation bridge"
    sourceDirectory.set(layout.projectDirectory.dir("src/main/native"))
    jniHeaders.set(File(System.getProperty("java.home"), "include"))
    architecture.set(when (val arch = System.getProperty("os.arch")) {
        "amd64", "x86_64" -> "x86_64"
        "arm64", "aarch64" -> "aarch64"
        else -> arch
    })
    outputDirectory.set(layout.buildDirectory.dir("generated/waylandEgl"))
    val linux = System.getProperty("os.name").startsWith("Linux", ignoreCase = true)
    val sources = layout.projectDirectory.file("src/main/native/wayland_egl.c").asFile
    onlyIf { linux && sources.isFile }
}
sourceSets.main { resources.srcDir(buildWaylandEgl.flatMap { it.outputDirectory }) }

// Skiko loads a native library; JDK 24+ warns about that, and a future release will block it.
val nativeAccessJvmArg = "--enable-native-access=ALL-UNNAMED"
// X11 has no property for the window class, so WindowClass.kt sets XToolkit's field; touch also
// reaches XToolkit and the AWT peer accessor (desktop/touch). The X11 package exists only in Linux
// runtimes; elsewhere the JVM would warn about opening it. Windows' dark title bar is set through
// DWM on the window's handle, which only its AWT peer gives (desktop/titlebar).
val launchJvmArgs = listOf(nativeAccessJvmArg) + when {
    System.getProperty("os.name").startsWith("Linux", ignoreCase = true) ->
        listOf("--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt=ALL-UNNAMED")
    System.getProperty("os.name").startsWith("Windows", ignoreCase = true) ->
        listOf("--add-exports=java.desktop/sun.awt=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt.windows=ALL-UNNAMED")
    else -> emptyList()
}
// Native Wayland touch reads JetBrains Runtime's display and surfaces. Only JBR has the package, and
// other runtimes warn about opening one they lack, so it is added only where JBR runs the app.
val jbrJvmArgs = listOf("--add-opens=java.desktop/sun.awt.wl=ALL-UNNAMED")

val appVersion = project.version.toString()
// MSI packaging requires a numeric version; build-info keeps the full development version.
val nativePackageVersion = Regex("""^(\d+\.\d+\.\d+)(?:[.+-].*)?$""")
    .matchEntire(appVersion)?.groupValues?.get(1) ?: appVersion

val prepareWindowsResources = tasks.register<PrepareWindowsResources>("prepareWindowsResources") {
    group = "distribution"
    description = "Stage checksum-verified Windows uv and bundled dependency notices"
    uvUrl.set("https://github.com/astral-sh/uv/releases/download/0.12.19/uv-x86_64-pc-windows-msvc.zip")
    uvSha256.set("6dbb02d79e419522f1c500f0adb1cddcff0cda7d59b0d66ea7f5e3b4a1b2f5f0")
    notices.from(rootProject.files("LICENSE.md", "shared/src/jvmMain/resources/ai/NOTICE.md"))
    notices.from(rootProject.fileTree("LICENSES"))
    notices.from(rootProject.fileTree("packaging/flatpak/licenses") { include("uv-*.txt") })
    jars.from(configurations.runtimeClasspath)
    outputDirectory.set(layout.buildDirectory.dir("windows/resources"))
}

/**
 * Deployment values that are not the same on every machine, as the Android app's build reads them:
 * a `-P` on the command line, then `local.properties` at the repository root (gitignored here), then
 * the default. `./gradlew :desktopApp:run -Pvive.cloudBaseUrl=http://192.168.1.20:5444`.
 */
val localProperties: Properties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}

fun localSetting(name: String, fallback: String): String =
    (project.findProperty(name) as String?)?.takeIf(String::isNotBlank)
        ?: localProperties.getProperty(name)?.takeIf(String::isNotBlank)
        ?: fallback

/**
 * Android's `vive.cloudBaseUrl`: replaces the managed sync server both profiles talk to, as it does
 * either Android build type. Unset, `DesktopBuildInfo` gives the development profile — Android's
 * debug build — the local Docker server and everything else `https://sync.vivenotes.net`.
 */
val cloudBaseUrlOverride = localSetting("vive.cloudBaseUrl", "")

/**
 * A Google OAuth client of the Desktop app type, in the project that holds the Android app's Web
 * client. One client serves both profiles; the local Docker server and the managed deployment must
 * each list its id in `GOOGLE_CLIENT_IDS`. The id is not secret (it is in every sign-in URL), and the
 * app carries no client secret: the managed server exchanges the code with it. Set locally in
 * `local.properties`, by `-P` (the Flathub manifest), or the release workflows'
 * `VIVE_GOOGLE_DESKTOP_CLIENT_ID`, which only fills in what `-P` and `local.properties` leave unset.
 * Empty leaves Sign in with Google disabled and explained, as an Android build without
 * `vive.googleWebClientId` does.
 */
val googleDesktopClientId = localSetting(
    "vive.googleDesktopClientId",
    providers.environmentVariable("VIVE_GOOGLE_DESKTOP_CLIENT_ID").orNull.orEmpty(),
)

compose.desktop {
    application {
        mainClass = "com.vivenotes.desktop.MainKt"
        jvmArgs += launchJvmArgs
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Vive Notes"
            packageVersion = nativePackageVersion
            description = "Handwritten and typed notes with offline math recognition"
            vendor = "CROWNBYTE LLC"
            licenseFile.set(rootProject.file("LICENSE.md"))
            // Reflection, FFM, XML/PDF, HTTPS and the Windows Java Access Bridge need modules
            // that jdeps cannot reliably infer from the classpath.
            includeAllModules = true
            windows {
                iconFile.set(rootProject.file("packaging/windows/ViveNotes.ico"))
                perUserInstall = true
                dirChooser = true
                menuGroup = "Vive Notes"
                menu = true
                shortcut = true
                upgradeUuid = "6d1f580e-dc54-4d47-bc21-c84aef8f8011"
            }
            if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
                appResourcesRootDir.set(prepareWindowsResources.flatMap { it.outputDirectory })
            }
        }
        // Release jars are the compiled jars, unshrunk. Compose's default ProGuard (7.8) cannot read
        // the Gradle JDK's Java 27 classes, and the JVM rejects what 7.10 writes: its optimizer
        // breaks okio (Guardsquare/proguard#533), its preverifier writes wrong stack map frames for
        // PageCanvas (a Kotlin local reusing the upper slot of a dead long), and shrinking without
        // preverification drops every method's frames.
        buildTypes.release.proguard {
            isEnabled = false
        }
    }
}

tasks.processResources {
    val values = mapOf(
        "appVersion" to appVersion,
        "cloudBaseUrl" to cloudBaseUrlOverride,
        "googleDesktopClientId" to googleDesktopClientId,
    )
    inputs.properties(values)
    // Only the properties are templates; the window icons are binary.
    filesMatching("build-info.properties") { expand(values) }
}

tasks.withType<Test>().configureEach {
    jvmArgs(launchJvmArgs)
}

// The JVM UI suites open real windows and send native clicks and keys on one shared display: run at
// once, their windows cover each other and take each other's input and focus. The configuration
// cache lets Gradle run tasks in parallel, so each suite waits for the shared one (CI also runs with
// one worker). `NativeUiSuiteOrderTest` checks the order.
val sharedUiSuite = ":shared:jvmTest"
// Off the session's display on a Linux desktop, as on CI.
apply(from = rootProject.file("gradle/test-display.gradle.kts"))

// Compose reads `compose.layers.type` once, for the first window or panel the JVM makes, so the
// Wayland host's popups, on layers of their own, are tested in a JVM that starts with them as the
// host does. `test` runs it after itself, whatever its own outcome.
val waylandPopupTests = "com.vivenotes.desktop.ToolkitPopupKeyboardContractTest"
val waylandPopupTest = tasks.register<Test>("waylandPopupTest") {
    group = "verification"
    description = "Runs the Wayland host's popup keyboard contract with its component popup layers."
    val regular = tasks.test.get()
    testClassesDirs = regular.testClassesDirs
    classpath = regular.classpath
    filter.includeTestsMatching(waylandPopupTests)
    systemProperty("compose.layers.type", "COMPONENT")
    mustRunAfter(sharedUiSuite)
}

tasks.register<Test>("nativeWaylandTest") {
    group = "verification"
    description = "Checks native Wayland EGL rendering and input on an owned JBR/Wayland display"
    val regular = tasks.test.get()
    testClassesDirs = regular.testClassesDirs
    classpath = regular.classpath
    dependsOn(tasks.testClasses)
    val runtime = providers.environmentVariable("VIVE_JBR_HOME").orNull
    if (runtime != null) executable = File(runtime, "bin/java").absolutePath
    val missingRuntime = runtime.isNullOrBlank()
    doFirst { check(!missingRuntime) { "nativeWaylandTest requires VIVE_JBR_HOME pointing to JetBrains Runtime" } }
    outputs.upToDateWhen { false }
    systemProperty("awt.toolkit.name", "WLToolkit")
    systemProperty("compose.layers.type", "COMPONENT")
    jvmArgs(jbrJvmArgs)
    providers.environmentVariable("VIVE_WAYLAND_SCREENSHOTS").orNull?.let {
        systemProperty("vivenotes.test.waylandScreenshotDir", it)
    }
    filter.includeTestsMatching("com.vivenotes.desktop.rendering.NativeWaylandRenderingTest")
    filter.includeTestsMatching("com.vivenotes.desktop.rendering.NativeInkReplayTest")
    filter.includeTestsMatching("com.vivenotes.desktop.touch.NativeWaylandInputTest")
    filter.includeTestsMatching("com.vivenotes.desktop.ToolkitPopupKeyboardContractTest")
    mustRunAfter(sharedUiSuite)
}

tasks.test {
    val settingsFile = rootProject.file("settings.gradle.kts")
    inputs.file(settingsFile)
    inputs.files(rootProject.files("build.gradle.kts", "gradle.properties", "gradle/libs.versions.toml",
        "shared/build.gradle.kts", "webApp/build.gradle.kts", "desktopApp/build.gradle.kts",
        "gradle/karma/managed-chromium.js", "gradle/karma/ink-engine.js",
        "gradle/browser-test-page.gradle.kts", "gradle/ink-engine.gradle.kts",
        "gradle/onenote-converter.gradle.kts", "gradle/test-display.gradle.kts",
        "gradle/tests/ratex-webpack.cjs", "webApp/webpack.config.d/ratex.js",
        "gradle/tests/dev-server-static.cjs", "webApp/webpack.config.d/dev-server.js"))
    inputs.file(rootProject.file("tools/lint/ResourceLint.java"))
    inputs.files(fileTree(rootProject.file("packaging/flatpak")))
    inputs.file(rootProject.file("Makefile"))
    inputs.files(fileTree(rootProject.file("packaging/appimage")))
    inputs.files(fileTree(rootProject.file("packaging/windows")))
    inputs.file(rootProject.file(".github/workflows/windows-msi.yml"))
    inputs.file(rootProject.file(".github/workflows/desktop-tests.yml"))
    inputs.file(rootProject.file(".github/workflows/flatpak.yml"))
    inputs.file(rootProject.file(".github/workflows/appimage.yml"))
    inputs.file(rootProject.file(".github/workflows/attach-release-artifacts.yml"))
    inputs.file(rootProject.file(".github/scripts/attach_release_artifacts.py"))
    inputs.file(rootProject.file(".github/scripts/ci-tests.init.gradle"))
    inputs.file(rootProject.file(".github/scripts/apt-update.sh"))
    inputs.files(fileTree(rootProject.file(".github/workflows")))
    inputs.file(rootProject.file(".github/tests/test_release_artifacts.py"))
    inputs.file(rootProject.file(".github/tests/test_flathub_ci.py"))
    inputs.file(rootProject.file(".github/workflows/flathub.yml"))
    inputs.file(rootProject.file(".github/flathub-ci.apparmor"))
    inputs.file(rootProject.file("packaging/flathub/run_ci.py"))
    systemProperty("vivenotes.test.projectRoot", rootProject.projectDir.absolutePath)
    systemProperty("vivenotes.test.appVersion", appVersion)
    systemProperty("vivenotes.test.settingsFile", settingsFile.absolutePath)
    systemProperty("vivenotes.test.gradleHome", gradle.gradleHomeDir!!.absolutePath)
    systemProperty("vivenotes.test.gradleUserHome", gradle.gradleUserHomeDir.absolutePath)
    filter.excludeTestsMatching(waylandPopupTests)
    finalizedBy(waylandPopupTest)
    mustRunAfter(sharedUiSuite)
}

// Installed distributions use the production profile. Gradle's everyday run uses a stable,
// separate development profile rooted at <repository>/devdb.
tasks.register<JavaExec>("runProduction") {
    group = "application"
    description = "Run Vive Notes with the production profile"
    mainClass.set("com.vivenotes.desktop.MainKt")
    classpath = sourceSets.main.get().runtimeClasspath
    jvmArgs(launchJvmArgs)
    systemProperty("vivenotes.profile", "production")
    workingDir = rootProject.projectDir
}

fun isJetBrainsRuntime(home: File): Boolean =
    File(home, "bin/java").canExecute() &&
        File(home, "release").takeIf { it.isFile }
            ?.useLines { lines -> lines.any { it.startsWith("IMPLEMENTOR=\"JetBrains") } } == true

fun findJetBrainsRuntime(): File? {
    val override = providers.environmentVariable("VIVE_JBR_HOME").orNull?.let(::File)
    if (override != null) {
        require(isJetBrainsRuntime(override)) { "VIVE_JBR_HOME must point to a JetBrains Runtime" }
        return override
    }

    val dataHome = providers.environmentVariable("XDG_DATA_HOME").orNull
        ?.let(::File) ?: File(System.getProperty("user.home"), ".local/share")
    val toolboxApps = File(dataHome, "JetBrains/Toolbox/apps")
    val candidates = listOfNotNull(
        providers.environmentVariable("JAVA_HOME").orNull?.let(::File),
        File(System.getProperty("java.home")),
    ) + toolboxApps.listFiles().orEmpty().filter { it.isDirectory }.map { File(it, "jbr") }
    return candidates.firstOrNull(::isJetBrainsRuntime)
}

val isLinuxWaylandSession = System.getProperty("os.name").startsWith("Linux", ignoreCase = true) &&
    (providers.environmentVariable("XDG_SESSION_TYPE").orNull.equals("wayland", ignoreCase = true) ||
        !providers.environmentVariable("WAYLAND_DISPLAY").orNull.isNullOrBlank())

// Gradle fixes the Java launcher before task actions run, so the runtime is chosen while
// configuring. Compose registers `run` and `runRelease` after evaluation and sets their executable in
// that registration, which would override a configureEach action. `runRelease` runs the release jars
// with the installed app's (production) profile. JBR also hosts the `--x11` fallback,
// whose XToolkit Main.kt selects explicitly. The doFirst action captures only locals: the
// configuration cache cannot serialize this script.
afterEvaluate {
    tasks.named<JavaExec>("run") {
        systemProperty("vivenotes.profile", "dev")
        workingDir = rootProject.projectDir
    }
    listOf("run", "runProduction", "runRelease").forEach { taskName ->
        tasks.named<JavaExec>(taskName) {
            val waylandSession = isLinuxWaylandSession
            val jbrHome = if (waylandSession) findJetBrainsRuntime() else null
            if (jbrHome != null) {
                setExecutable(File(jbrHome, "bin/java").absolutePath)
                jvmArgs(jbrJvmArgs)
            }
            val missingJbr = waylandSession && jbrHome == null
            doFirst {
                check(!missingJbr || "--x11" in (this as JavaExec).args) {
                    "Native Wayland needs JetBrains Runtime. Install it via JetBrains Toolbox, " +
                        "set VIVE_JBR_HOME, or run with --args='--x11'."
                }
            }
        }
    }
}

// Flatpak and AppImage bundle the complete JBR separately; keep their payloads independent of
// jpackage's JDK.
fun Sync.stageLinuxJars(destination: String) {
    dependsOn(tasks.jar)
    into(layout.buildDirectory.dir(destination))
    // Different Maven groups can publish the same jar name (AndroidX/JetBrains lifecycle).
    // Keep both on the flat classpath; identical artifacts can be copied once.
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.runtimeClasspath) {
        eachFile {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes()).take(8).joinToString("") { "%02x".format(it) }
            name = "$digest-$name"
        }
    }
    from(tasks.jar)
}

tasks.register<Sync>("stageFlatpak") {
    group = "distribution"
    description = "Stage the production JVM jars for Linux Flatpak packaging"
    stageLinuxJars("flatpak/payload/lib")
}

tasks.register<Sync>("stageAppImage") {
    group = "distribution"
    description = "Stage the production JVM jars for Linux AppImage packaging"
    stageLinuxJars("appimage/AppDir/usr/lib")
}
