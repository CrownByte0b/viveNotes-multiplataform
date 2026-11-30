package com.vivenotes.ai

/**
 * What "Give me the best" shows about PaddleOCR-VL-1.6, the picture reader the Models pane
 * downloads, beside the same three figures [FormulaEngine] gives each Math model.
 */
object PictureReaderModel {
    /**
     * Hugging Face's count for `PaddlePaddle/PaddleOCR-VL-1.6`'s weights, 958,588,736, which its
     * page writes as "1.0B params". The GGUF pair the app downloads holds 905.6 M of them: 466.7 M
     * in the language model, 438.9 M in the vision encoder and projector.
     */
    const val PARAMETER_MILLIONS = 959

    /** Both GGUF files are BF16, bar 1.9 M norm and bias values kept in FP32. */
    val weights = WeightFormat.Bf16

    /**
     * The most of the RTX 4080 SUPER's memory `llama-server` held, started as the app starts it
     * (`-c 16384 -np 4`), reading 2048-pixel pages four at once as the app sends them, each to its
     * 2048-token cap (2026-11-29, `nvidia-smi` per process every 0.2 s). Loaded it holds 1944 MiB and
     * after a first round of four 2114–2122 MiB; the first time four slots that already hold a
     * reading take new ones it grows once, to 4316 MiB in two servers and 5548 MiB in two others,
     * and stays there however many rounds follow. Turning the prompt cache off (`--cache-ram 0`)
     * changed nothing.
     */
    const val PEAK_GRAPHICS_MEMORY_BYTES = 5_548L * 1024 * 1024
}
