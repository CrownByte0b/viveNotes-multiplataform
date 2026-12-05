package com.vivenotes.ai

import com.vivenotes.diagnostics.DebugLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The first launch's choice between the processor and the graphics card for the ONNX models: the
 * user is not asked, and "Give me the best"'s switch is set for them ([AiModelStore.chooseGraphicsCard]).
 *
 * - A computer without a graphics card of its own ([hasCardOfItsOwn]: built-in graphics only, a
 *   virtual machine, none, or a reading that failed) gets the processor, and nothing is downloaded.
 *   The switch says the card is not recommended there too.
 * - Otherwise the WebGPU runtime is downloaded and the card's self-test decides
 *   ([GpuAccelerator.awaitVerdict]): on when the card is [GpuOutcome.Faster], off for any other
 *   verdict. A saved verdict that still holds decides at once.
 *
 * Made once per installation: nothing happens once the switch has been decided, by an earlier
 * choice or by the user, and a press while it is being made wins. When the runtime does not
 * download or the card cannot be tested, nothing is decided, and the next launch tries again.
 */
class FirstLaunchGraphicsCard internal constructor(
    private val models: AiModelStore,
    /** The self-test's verdict for this computer, testing first if there is none; see [GpuAccelerator.awaitVerdict]. */
    private val verdict: suspend () -> GpuVerdict?,
    private val log: DebugLog,
    dispatcher: CoroutineDispatcher,
) : AutoCloseable {
    constructor(models: AiModelStore, card: GpuAccelerator, log: DebugLog = DebugLog()) :
        this(models, card::awaitVerdict, log, Dispatchers.IO)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var job: Job? = null
    private val _running = MutableStateFlow(false)

    /**
     * Whether the choice is being made: from the launch's check of the runtime until the switch is
     * set, or left for the next launch. False on every launch after the one that made it.
     */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** Makes the choice in the background, if it is still to be made. Only the first call counts. */
    fun start() {
        synchronized(this) {
            if (job != null) return
            job = scope.launch { decide() }
        }
    }

    /** Waits until the choice started by [start] has been made, or left for the next launch. */
    internal suspend fun join() {
        synchronized(this) { job }?.join()
    }

    /** Stops a choice under way; the next launch makes it. */
    override fun close() = scope.cancel()

    private suspend fun decide() {
        val checked = models.state.first { it.gpuRuntime != AiModelInstallState.Verifying }
        if (models.gpuRuntimeBytes == 0L || checked.graphicsCardDecided) return
        _running.value = true
        try {
            log.event("ai") { "graphics card choice: first launch, deciding" }
            if (!models.readHardware().hasCardOfItsOwn) {
                models.chooseGraphicsCard(false, "no graphics card of its own")
                return
            }
            if (models.state.value.gpuRuntime != AiModelInstallState.Installed) {
                models.downloadGpuRuntime()
                val ended = models.state.first {
                    it.graphicsCardDecided || it.gpuRuntime == AiModelInstallState.Installed ||
                        it.gpuRuntime is AiModelInstallState.Failed
                }
                if (ended.graphicsCardDecided) return
                if (ended.gpuRuntime is AiModelInstallState.Failed) {
                    log.event("ai") { "graphics card choice left for the next launch: the WebGPU runtime did not download" }
                    return
                }
            }
            val verdict = verdict()
            if (verdict == null) {
                if (!models.state.value.graphicsCardDecided) {
                    log.event("ai") { "graphics card choice left for the next launch: the card could not be tested" }
                }
                return
            }
            models.chooseGraphicsCard(verdict.outcome == GpuOutcome.Faster, "self-test ${verdict.describe()}")
        } finally {
            _running.value = false
        }
    }
}
