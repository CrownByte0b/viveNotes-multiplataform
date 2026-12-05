package com.vivenotes.startup

import com.vivenotes.ai.AiModels
import com.vivenotes.math.MathRuntime
import com.vivenotes.math.MathRuntimeState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

/** Setup the app does by itself, in the background, the first time it runs. */
enum class FirstLaunchTask {
    /** Python and SymPy, which the math engine runs on, being installed. */
    MathEngine,

    /** The default formula model, fetched because no formula model is installed. */
    FormulaModel,

    /** The choice between the processor and the graphics card for the models, being made. */
    GraphicsCard,
}

/**
 * The [FirstLaunchTask]s under way, for the top bar's badge: empty when none is, which is every
 * launch once setup has finished. Each task counts only while it is the launch's own doing, never
 * for something the user asked for later: [math] while it installs ([MathRuntimeState.Installing];
 * a launch's check is not an install), [models] while their [launch download][com.vivenotes.ai.AiModelsState.launchDownload]
 * runs, and [graphicsCard] while it holds true. Any of them may be absent.
 */
fun firstLaunchTasks(
    math: MathRuntime?,
    models: AiModels?,
    graphicsCard: Flow<Boolean>?,
): Flow<Set<FirstLaunchTask>> = combine(
    math?.state ?: flowOf(null),
    models?.state ?: flowOf(null),
    graphicsCard ?: flowOf(false),
) { mathState, modelsState, choosing ->
    buildSet {
        if (mathState is MathRuntimeState.Installing) add(FirstLaunchTask.MathEngine)
        if (modelsState?.launchDownload != null) add(FirstLaunchTask.FormulaModel)
        if (choosing) add(FirstLaunchTask.GraphicsCard)
    }
}.distinctUntilChanged()
