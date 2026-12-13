import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrTarget
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsExec

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    @OptIn(ExperimentalJsTestDsl::class)
    js {
        browser {
            test {
                chromium()
            }
        }
        binaries.executable()
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser {
            testTask {
                // Wasm tests run in Karma, reusing the Chromium that Kotlin installs for the JS tests.
                // Since Kotlin 2.5 that install task is per browser (kotlinInstallPlaywright<Browser>).
                dependsOn("kotlinInstallPlaywrightChromium")
                environment("VIVE_PLAYWRIGHT_MODULE",
                    rootProject.layout.buildDirectory.dir("js/node_modules/playwright").get().asFile.absolutePath)
                providers.gradleProperty("kotlin.gradle.playwright.browsers.path").orNull?.let {
                    environment("PLAYWRIGHT_BROWSERS_PATH", it)
                }
                useKarma {
                    useChromeHeadless()
                    useConfigDirectory(rootProject.file("gradle/karma"))
                }
            }
        }
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))

            implementation(libs.compose.ui)
            implementation(libs.kotlinx.coroutinesCore)
        }
        jsTest.dependencies {
            npm("mocha", libs.versions.mocha)
        }
    }
}

apply(from = rootProject.file("gradle/browser-test-page.gradle.kts"))

// ByteInk's Ink engine, served at ink/ beside the Wasm bundle.
apply(from = rootProject.file("gradle/ink-engine.gradle.kts"))
kotlin.sourceSets.named("wasmJsMain") {
    resources.srcDir(files(layout.buildDirectory.dir("generated/inkEngine")).builtBy("inkEngineAssets"))
}

val webBundlingTest = NodeJsExec.register(
    (kotlin.targets.getByName("js") as KotlinJsIrTarget).compilations.getByName("main"),
    "webBundlingTest",
) {
    group = "verification"
    description = "Check RaTeX ESM interoperability with Kotlin/JS using the real Webpack package."
    sourceMapStackTraces = false
    inputFileProperty.set(rootProject.layout.projectDirectory.file("gradle/tests/ratex-webpack.cjs"))
    val fragment = layout.projectDirectory.file("webpack.config.d/ratex.js")
    inputs.file(fragment)
    args(rootProject.layout.buildDirectory.dir("js/node_modules").get().asFile.absolutePath,
        fragment.asFile.absolutePath)
}

val webDevServerTest = NodeJsExec.register(
    (kotlin.targets.getByName("js") as KotlinJsIrTarget).compilations.getByName("main"),
    "webDevServerTest",
) {
    group = "verification"
    description = "Check that the dev server publishes the web app, not the checkout around it."
    sourceMapStackTraces = false
    inputFileProperty.set(rootProject.layout.projectDirectory.file("gradle/tests/dev-server-static.cjs"))
    val fragment = layout.projectDirectory.file("webpack.config.d/dev-server.js")
    inputs.file(fragment)
    args(rootProject.layout.buildDirectory.dir("js/node_modules").get().asFile.absolutePath,
        fragment.asFile.absolutePath)
}

tasks.named("check") {
    dependsOn(webBundlingTest, webDevServerTest)
}
