package com.vivenotes.startup

import com.vivenotes.ai.AiModelInstallState
import com.vivenotes.ai.AiModels
import com.vivenotes.ai.AiModelsState
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.math.MathInstallStep
import com.vivenotes.math.MathRuntime
import com.vivenotes.math.MathRuntimeState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the top bar's badge follows: each first-launch task while it is the launch's own doing,
 * and nothing once they are done or on a launch with nothing to do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FirstLaunchTasksTest {
    private class Math(state: MathRuntimeState = MathRuntimeState.Checking) : MathRuntime {
        override val state = MutableStateFlow(state)
        override fun install() {}
        override fun remove() {}
    }

    private class Models(state: AiModelsState = AiModelsState()) : AiModels {
        override val state = MutableStateFlow(state)
        override fun download(engine: FormulaEngine) {}
        override fun delete(engine: FormulaEngine) {}
        override fun selectFormulaEngine(engine: FormulaEngine) {}
    }

    @Test
    fun eachTaskCountsWhileItIsTheLaunchsOwn() = runTest {
        val math = Math()
        val models = Models()
        val choosing = MutableStateFlow(false)
        val seen = mutableListOf<Set<FirstLaunchTask>>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) {
            firstLaunchTasks(math, models, choosing).toList(seen)
        }

        math.state.value = MathRuntimeState.Installing(MathInstallStep.DownloadingPython)
        models.state.value = models.state.value.copy(launchDownload = FormulaEngine.UniMerNetSmall,
            uniMerNetSmall = AiModelInstallState.Downloading(0, 1))
        choosing.value = true
        // The next install step is the same task: nothing changes for the badge.
        math.state.value = MathRuntimeState.Installing(MathInstallStep.InstallingPackages)
        math.state.value = MathRuntimeState.Ready("3.13.15", "1.14.0")
        models.state.value = models.state.value.copy(launchDownload = null, uniMerNetSmall = AiModelInstallState.Installed)
        choosing.value = false
        collecting.cancel()

        assertEquals(listOf(
            emptySet(),
            setOf(FirstLaunchTask.MathEngine),
            setOf(FirstLaunchTask.MathEngine, FirstLaunchTask.FormulaModel),
            setOf(FirstLaunchTask.MathEngine, FirstLaunchTask.FormulaModel, FirstLaunchTask.GraphicsCard),
            setOf(FirstLaunchTask.FormulaModel, FirstLaunchTask.GraphicsCard),
            setOf(FirstLaunchTask.GraphicsCard),
            emptySet(),
        ), seen)
    }

    /** A later launch checks what is installed, and a download the user asks for is theirs: neither is setup. */
    @Test
    fun checksAndTheUsersOwnDownloadsAreNoTask() = runTest {
        val math = Math(MathRuntimeState.Checking)
        val models = Models(AiModelsState(uniMerNetBase = AiModelInstallState.Downloading(10, 100),
            gpuRuntime = AiModelInstallState.Downloading(1, 7)))
        assertEquals(emptySet(), firstLaunchTasks(math, models, MutableStateFlow(false)).first())

        math.state.value = MathRuntimeState.Failed("uv could not reach the network")
        assertEquals(emptySet(), firstLaunchTasks(math, models, null).first())
        assertEquals(emptySet(), firstLaunchTasks(null, null, null).first())
        assertEquals(setOf(FirstLaunchTask.GraphicsCard), firstLaunchTasks(null, null, MutableStateFlow(true)).first())
    }
}
