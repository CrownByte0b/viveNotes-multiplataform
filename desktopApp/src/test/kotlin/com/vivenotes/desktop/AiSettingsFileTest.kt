package com.vivenotes.desktop

import com.vivenotes.ai.AiModelChoices
import com.vivenotes.ai.FormulaEngine
import com.vivenotes.ai.GpuOutcome
import com.vivenotes.ai.GpuVerdict
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiSettingsFileTest {
    @Test
    fun smallChoiceAndDeletedModelsRoundTripWithoutRenamingLegacyChoices() {
        val file = Files.createTempFile("ai-settings-small", ".properties").toFile()
        try {
            val store = AiSettingsFile(file)
            val choices = AiModelChoices(
                formulaEngine = FormulaEngine.UniMerNetSmall,
                deletedFormulaEngines = setOf(FormulaEngine.UniMerNetSmall, FormulaEngine.UniMerNetTiny),
            )
            store.save(choices)
            assertEquals(choices, AiSettingsFile(file).load())
            file.writeText("formulaEngine=UniMerNetTiny\ndeletedFormulaModels=UniMerNetSmall,FormulaNetS\n")
            assertEquals(
                AiModelChoices(FormulaEngine.UniMerNetTiny, setOf(FormulaEngine.UniMerNetSmall, FormulaEngine.FormulaNetS)),
                store.load(),
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun baseChoiceAndDeletionRoundTripByItsName() {
        val file = Files.createTempFile("ai-settings-base", ".properties").toFile()
        try {
            val store = AiSettingsFile(file)
            store.save(AiModelChoices(formulaEngine = FormulaEngine.UniMerNetBase))
            assertEquals(AiModelChoices(FormulaEngine.UniMerNetBase), AiSettingsFile(file).load())
            file.writeText("formulaEngine=UniMerNetSmall\ndeletedFormulaModels=UniMerNetBase\n")
            assertEquals(
                AiModelChoices(FormulaEngine.UniMerNetSmall, setOf(FormulaEngine.UniMerNetBase)),
                store.load(),
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun noChoiceUntilOneIsMadeAndEveryChoiceIsKept() {
        val directory = Files.createTempDirectory("ai-settings").toFile()
        try {
            val file = File(directory, "config/ai.properties")
            val store = AiSettingsFile(file)
            assertEquals(AiModelChoices(), store.load())

            val choices = AiModelChoices(
                formulaEngine = FormulaEngine.FormulaNetS,
                deletedFormulaEngines = setOf(FormulaEngine.UniMerNetTiny, FormulaEngine.FormulaNetS),
            )
            store.save(choices)
            assertEquals(choices, AiSettingsFile(file).load())

            store.save(AiModelChoices(deletedFormulaEngines = setOf(FormulaEngine.FormulaNetS)))
            assertEquals(AiModelChoices(deletedFormulaEngines = setOf(FormulaEngine.FormulaNetS)), store.load())
        } finally {
            directory.deleteRecursively()
        }
    }

    /** A model this build does not know — a later version's, say — is no choice at all. */
    @Test
    fun unknownModelNamesAreIgnored() {
        val file = Files.createTempFile("ai-settings-unknown", ".properties").toFile()
        try {
            file.writeText("formulaEngine=TexoLarge\ndeletedFormulaModels=FormulaNetS, Nonsense,,UniMerNetTiny\n")
            assertEquals(
                AiModelChoices(
                    formulaEngine = null,
                    deletedFormulaEngines = setOf(FormulaEngine.FormulaNetS, FormulaEngine.UniMerNetTiny),
                ),
                AiSettingsFile(file).load(),
            )
        } finally {
            file.delete()
        }
    }

    /** The model choices and the graphics card's verdict share the file, and neither save drops the other. */
    @Test
    fun theGraphicsCardVerdictIsKeptBesideTheChoices() {
        val directory = Files.createTempDirectory("ai-settings-gpu").toFile()
        try {
            val file = File(directory, "ai.properties")
            val store = AiSettingsFile(file)
            assertNull(store.loadGpuVerdict())
            val choices = AiModelChoices(FormulaEngine.UniMerNetSmall, setOf(FormulaEngine.FormulaNetS))
            val verdict = GpuVerdict("5d41402abc4b2a76b9719d911017c592", GpuOutcome.Faster, adapter = 0,
                device = "NVIDIA GeForce RTX 4080 SUPER", processorMillis = 44.9, graphicsMillis = 5.6)

            store.save(choices)
            store.saveGpuVerdict(verdict)
            assertEquals(choices, AiSettingsFile(file).load())
            assertEquals(verdict, AiSettingsFile(file).loadGpuVerdict())

            store.save(AiModelChoices(deletedFormulaEngines = setOf(FormulaEngine.UniMerNetTiny)))
            assertEquals(verdict, store.loadGpuVerdict(), "saving the choices keeps the verdict")
            val slower = GpuVerdict("7d793037a0760186574b0282f2f435e7", GpuOutcome.Slower, device = "AMD Raphael",
                processorMillis = 44.9, graphicsMillis = 129.0)
            store.saveGpuVerdict(slower)
            assertEquals(slower, store.loadGpuVerdict())
            // A Linux laptop with Intel graphics alone: the card the app leaves alone, and no times.
            val unsupported = GpuVerdict("0cc175b9c0f1b6a831c399e269772661", GpuOutcome.Unsupported, device = "Intel Iris Xe Graphics")
            store.saveGpuVerdict(unsupported)
            assertEquals(unsupported, AiSettingsFile(file).loadGpuVerdict())
            assertFalse(file.readText().contains("gpuProcessorMillis"), file.readText())
            store.saveGpuVerdict(slower)
            assertEquals(AiModelChoices(deletedFormulaEngines = setOf(FormulaEngine.UniMerNetTiny)), store.load(),
                "saving the verdict keeps the choices")

            store.saveGpuVerdict(null)
            assertNull(store.loadGpuVerdict())
            assertFalse(file.readText().contains("gpu"), file.readText())
            assertEquals(AiModelChoices(deletedFormulaEngines = setOf(FormulaEngine.UniMerNetTiny)), store.load())
        } finally {
            directory.deleteRecursively()
        }
    }

    /** The graphics card switch is on unless the file says "false", and the verdict's saves keep it. */
    @Test
    fun theGraphicsCardSwitchIsOnUnlessTurnedOffAndKeptBesideTheVerdict() {
        val directory = Files.createTempDirectory("ai-settings-switch").toFile()
        try {
            val file = File(directory, "ai.properties")
            val store = AiSettingsFile(file)
            assertTrue(store.load().useGraphicsCard, "on before any choice")
            val verdict = GpuVerdict("5d41402abc4b2a76b9719d911017c592", GpuOutcome.Faster, adapter = 0)
            store.saveGpuVerdict(verdict)

            val off = AiModelChoices(FormulaEngine.UniMerNetSmall, useGraphicsCard = false)
            store.save(off)
            assertEquals(off, AiSettingsFile(file).load())
            assertEquals(verdict, AiSettingsFile(file).loadGpuVerdict(), "saving the switch keeps the verdict")
            assertTrue("useGraphicsCard=false" in file.readText(), file.readText())
            store.saveGpuVerdict(null)
            assertEquals(off, store.load(), "saving the verdict keeps the switch")

            store.save(off.copy(useGraphicsCard = true))
            assertTrue(AiSettingsFile(file).load().useGraphicsCard)
            file.writeText("useGraphicsCard= false \n")
            assertFalse(store.load().useGraphicsCard)
            file.writeText("useGraphicsCard=sometimes\n")
            assertTrue(store.load().useGraphicsCard, "only false turns it off")
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * Whether the switch has been decided, by the user or the first launch, is kept beside it. A
     * file from before that was kept counts an explicit off, which only a press saved, as decided,
     * and anything else as still to decide.
     */
    @Test
    fun whetherTheSwitchWasDecidedIsKeptAndOlderFilesCountAnOffAsDecided() {
        val directory = Files.createTempDirectory("ai-settings-decided").toFile()
        try {
            val file = File(directory, "ai.properties")
            val store = AiSettingsFile(file)
            assertFalse(store.load().graphicsCardDecided, "nothing decided before any choice")

            val chosen = AiModelChoices(useGraphicsCard = true, graphicsCardDecided = true)
            store.save(chosen)
            assertTrue("graphicsCardDecided=true" in file.readText(), file.readText())
            assertEquals(chosen, AiSettingsFile(file).load())
            store.saveGpuVerdict(GpuVerdict("5d41402abc4b2a76b9719d911017c592", GpuOutcome.Slower))
            assertEquals(chosen, store.load(), "saving the verdict keeps it")

            file.writeText("formulaEngine=UniMerNetSmall\nuseGraphicsCard=false\n")
            assertTrue(store.load().graphicsCardDecided, "an older file's off was the user's")
            file.writeText("formulaEngine=UniMerNetSmall\nuseGraphicsCard=true\n")
            assertFalse(store.load().graphicsCardDecided, "an older file's on was only the default, saved with another choice")
            file.writeText("useGraphicsCard=true\ngraphicsCardDecided=maybe\n")
            assertFalse(store.load().graphicsCardDecided, "only true counts")
        } finally {
            directory.deleteRecursively()
        }
    }

    /** A verdict this build cannot read is no verdict: the card is tested again rather than guessed at. */
    @Test
    fun anUnreadableVerdictIsNone() {
        val file = Files.createTempFile("ai-settings-gpu-unknown", ".properties").toFile()
        try {
            file.writeText("gpuTestKey=abc\ngpuTestOutcome=Sideways\n")
            assertNull(AiSettingsFile(file).loadGpuVerdict())
            file.writeText("gpuTestOutcome=Faster\ngpuAdapter=0\n")
            assertNull(AiSettingsFile(file).loadGpuVerdict())
            file.writeText("gpuTestKey=abc\ngpuTestOutcome=NoGraphicsCard\ngpuAdapter=first\ngpuProcessorMillis=fast\n")
            assertEquals(GpuVerdict("abc", GpuOutcome.NoGraphicsCard), AiSettingsFile(file).loadGpuVerdict())
        } finally {
            file.delete()
        }
    }
}
