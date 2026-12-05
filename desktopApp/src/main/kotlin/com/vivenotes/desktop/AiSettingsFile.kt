package com.vivenotes.desktop

import com.vivenotes.ai.AiModelChoices
import com.vivenotes.ai.AiModelPreferences
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ai.GpuOutcome
import com.vivenotes.ai.GpuVerdict
import java.io.File
import java.util.Properties

/**
 * Which formula model the user picked with Use, and which ones they deleted: Android's `ai`
 * DataStore, as a properties file beside the other device preferences. Also whether the models may
 * use the graphics card, which only an explicit "false" turns off, and whether that switch has been
 * decided yet, by the user or by the first launch's choice. In a file from before that key existed,
 * an explicit "false" was the user's press, so it counts as decided. What is installed is never stored
 * here; the model store reads that from the model files themselves.
 *
 * The graphics card self-test's verdict is kept here too. Each save rewrites only its own keys, so
 * the choices and the verdict never overwrite each other.
 */
internal class AiSettingsFile(private val file: File) : AiModelPreferences {
    override fun load(): AiModelChoices {
        val values = file.readProperties() ?: return AiModelChoices()
        val useGraphicsCard = values.getProperty(USE_GRAPHICS_CARD)?.trim() != "false"
        return AiModelChoices(
            formulaEngine = values.getProperty(FORMULA_ENGINE)?.let(::engineNamed),
            deletedFormulaEngines = values.getProperty(DELETED_FORMULA_MODELS).orEmpty()
                .split(',').mapNotNullTo(mutableSetOf(), ::engineNamed),
            useGraphicsCard = useGraphicsCard,
            // A file from before the key existed: only the user's press ever saved "false".
            graphicsCardDecided = values.getProperty(GRAPHICS_CARD_DECIDED)?.trim()?.let { it == "true" } ?: !useGraphicsCard,
        )
    }

    override fun save(choices: AiModelChoices) = update { values ->
        values.remove(FORMULA_ENGINE)
        choices.formulaEngine?.let { values.setProperty(FORMULA_ENGINE, it.name) }
        values.setProperty(DELETED_FORMULA_MODELS,
            choices.deletedFormulaEngines.sortedBy(FormulaEngine::ordinal).joinToString(",") { it.name })
        values.setProperty(USE_GRAPHICS_CARD, choices.useGraphicsCard.toString())
        values.setProperty(GRAPHICS_CARD_DECIDED, choices.graphicsCardDecided.toString())
    }

    /** Null without a verdict, or with one this build cannot read: the card is then tested again. */
    override fun loadGpuVerdict(): GpuVerdict? {
        val values = file.readProperties() ?: return null
        val key = values.getProperty(GPU_KEY)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val outcome = GpuOutcome.entries.firstOrNull { it.name == values.getProperty(GPU_OUTCOME)?.trim() } ?: return null
        return GpuVerdict(
            key = key,
            outcome = outcome,
            adapter = values.getProperty(GPU_ADAPTER)?.trim()?.toIntOrNull(),
            device = values.getProperty(GPU_DEVICE)?.takeIf { it.isNotBlank() },
            processorMillis = values.getProperty(GPU_PROCESSOR_MILLIS)?.trim()?.toDoubleOrNull(),
            graphicsMillis = values.getProperty(GPU_GRAPHICS_MILLIS)?.trim()?.toDoubleOrNull(),
        )
    }

    override fun saveGpuVerdict(verdict: GpuVerdict?) = update { values ->
        GPU_KEYS.forEach(values::remove)
        if (verdict != null) {
            values.setProperty(GPU_KEY, verdict.key)
            values.setProperty(GPU_OUTCOME, verdict.outcome.name)
            verdict.adapter?.let { values.setProperty(GPU_ADAPTER, it.toString()) }
            verdict.device?.let { values.setProperty(GPU_DEVICE, it) }
            verdict.processorMillis?.let { values.setProperty(GPU_PROCESSOR_MILLIS, it.toString()) }
            verdict.graphicsMillis?.let { values.setProperty(GPU_GRAPHICS_MILLIS, it.toString()) }
        }
    }

    /** Rewrites the file with [change] made to what it holds now. */
    private fun update(change: (Properties) -> Unit) = synchronized(WRITES) {
        val values = file.readProperties() ?: Properties()
        change(values)
        file.writePropertiesAtomically(values, "ViveNotes model preferences")
    }

    private fun engineNamed(name: String): FormulaEngine? = FormulaEngine.entries.firstOrNull { it.name == name.trim() }

    private companion object {
        /** One write at a time across the app: the store and the graphics card write from their own threads. */
        val WRITES = Any()

        const val FORMULA_ENGINE = "formulaEngine"
        const val DELETED_FORMULA_MODELS = "deletedFormulaModels"
        const val USE_GRAPHICS_CARD = "useGraphicsCard"
        const val GRAPHICS_CARD_DECIDED = "graphicsCardDecided"

        const val GPU_KEY = "gpuTestKey"
        const val GPU_OUTCOME = "gpuTestOutcome"
        const val GPU_ADAPTER = "gpuAdapter"
        const val GPU_DEVICE = "gpuDevice"
        const val GPU_PROCESSOR_MILLIS = "gpuProcessorMillis"
        const val GPU_GRAPHICS_MILLIS = "gpuGraphicsMillis"
        val GPU_KEYS = listOf(GPU_KEY, GPU_OUTCOME, GPU_ADAPTER, GPU_DEVICE, GPU_PROCESSOR_MILLIS, GPU_GRAPHICS_MILLIS)
    }
}
