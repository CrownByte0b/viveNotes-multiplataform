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

    /**
     * What it asks of the computer:
     *
     * - A graphics card of its own, never integrated graphics. At its 5.4 GB peak
     *   ([PEAK_GRAPHICS_MEMORY_BYTES]) a 6 GB card is the least it fits on, and an 8 GB card leaves
     *   room for what the desktop keeps on the card: good.
     * - Memory: its server, started without a prompt cache (and on Linux with two memory pools),
     *   peaks at 1.1 GB of the computer's own while it loads and then levels off near 0.9 GB however
     *   many pages follow (48 pages read four at once, 2026-12-08; 1.7 GB with glibc's default
     *   pools). llama.cpp's default 8 GiB prompt cache had grown it to 3.6 GB by then. Beside the
     *   app that makes 8 GB the least and 16 GB good.
     * - Threads: the card reads, but the server kept 1.1 to 2.5 threads busy on average meanwhile,
     *   and the app finds the layout and reads lines on its own: four the least, eight good.
     */
    val requirements = ModelRequirements(
        minimum = MachineSpec(memoryGigabytes = 8, threads = 4, graphicsGigabytes = 6),
        good = MachineSpec(memoryGigabytes = 16, threads = 8, graphicsGigabytes = 8),
    )
}
