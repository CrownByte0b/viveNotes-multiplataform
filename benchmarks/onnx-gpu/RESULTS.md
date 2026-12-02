# ONNX Runtime on the GPU: measurements, 2026-12-02

Question: would running the app's ONNX models on a graphics card be worth it, and which execution
provider (EP) fits a desktop app? No production code was changed. The plan built on these
measurements is in `memory/gpu-inference.md`.

## Environment

Ryzen 9 7900X (12 cores / 24 threads), 30 GB RAM, RTX 4080 SUPER 16 GB (driver 620.73.04, CUDA 13.5)
plus the CPU's Radeon 610M iGPU; Fedora 44. ONNX Runtime 1.32.0 everywhere (the app's pin). Python
3.13 venvs, one per runtime (`USAGE.md`); the JVM check used the app's own Maven CPU jar. Machine
idle (load 0.3). Raw numbers: `benchmarks/results/2026-12-02-onnx-gpu/*.json`.

Models: the bundled PP-OCRv6 Small detector (`det`, 960x704 input) and recognizer (`rec`, 48 px tall
lines), PP-DocLayoutV3 (`layout`, 800x800), and UniMERNet Small/Tiny/Base as shipped (**INT8**
dynamic quantization: `DynamicQuantizeLinear` + `MatMulInteger`). `uni-small-fp32`/`-fp16` are
GPU-style stand-ins made by `dequantize.py` (the INT8 weights dequantized, so the same architecture
and FLOPs) and `to_fp16.py`; they read the fixture formula exactly as the INT8 model does. The
formula fixture is `jvmTest/resources/ai/unimernet-small-handwriting.png` (37 tokens,
`\sum\limits_{n=1}^{\infty}e^{-7n}`, same reading on every EP and model variant).

## Warm latency, one item at a time (median)

| Model | CPU 4 threads (app) | CPU 12 | CUDA | WebGPU (RTX) | TensorRT-RTX | WebGPU (Radeon 610M) |
|---|---:|---:|---:|---:|---:|---:|
| Detector, 960x704 | 44.9 ms | 40.4 | **2.9** | 5.5 | 6.9 | 129 |
| Text line, widths seen before | 10.7 ms | 7.9 | 13.3 ¹ | **3.3** | 3.8 | — |
| Text line, width never seen | 15.5 ms | 11.0 | 20.9 ¹ | 10.0 | 351 ² | — |
| Layout, 800x800 | 405 ms | 251 | 28.2 | 55.0 | **10.2** | 1127 |
| UniMERNet Small **INT8** (shipped) | **195 ms** | 238 | 250 | 1591 | 196 ³ | — |
| UniMERNet Small FP32 stand-in | 520 ms | 506 | 73.6 | 294 | 60.0 | — |
| UniMERNet Small FP16 stand-in | — | — | 81.7 | 328 | **49.9** | — |
| UniMERNet-T INT8 / Base INT8 | 121 / 301 ms | 187 / 329 | 185 / 356 | — | — | — |

¹ CUDA's convolution state thrashes once more than ~5–8 distinct line widths alternate (`shapes`):
≤5 widths 1.0 ms per line, 10+ widths ~20 ms, every new width ~22 ms. Rounding widths up to
multiples of 160 px (10 shapes in this set) gave 6.3 ms, new widths 2.6 ms.
² TensorRT-RTX compiles per new input shape: ~350 ms per new width; 4.4 ms with 160 px buckets.
³ INT8 nodes fall back to the CPU EP: the same speed as the CPU.

UniMERNet breakdown (CPU INT8): encoder 75 ms + 38 decoder steps × 3.1 ms. On CUDA FP32 the encoder
is 9.4 ms and a step 1.7 ms; on WebGPU FP32 a step is 7.4 ms (slower than the CPU's INT8 step).
Profiling the CPU decoder: recomputing cross-attention keys/values of the encoder memory every step
is ~20–26% of its kernel time; the rest is many small ops (Reshape/Transpose/Concat ~25%).

## First-use costs (session creation + first run)

| | Detector | Layout | UniMERNet Small FP16 |
|---|---|---|---|
| CPU | 24 + 64 ms | 211 + 462 ms | (INT8) 338 + 200 ms |
| CUDA | 196 + 300 ms (CUDA context) | 184 + 240 ms | 924 + 727 ms |
| WebGPU, first ever | 264 + 221 ms | 275 + 818 ms | 831 + 776 ms |
| WebGPU, next process (driver shader cache) | 189 + 44 ms | 271 + 181 ms | — |
| TensorRT-RTX (no engine cache) | 1782 + 2245 ms | 5175 + 2165 ms | 11339 + 391 ms |

Text lines on WebGPU: the first pass over 25 new widths took 722 ms (40 lines), then 134 ms.

## Graphics memory (this process, nvidia-smi, cumulative as models load)

CUDA: detector 528 MiB → + recognizer → + layout 1302 MiB → + UniMERNet FP32 2884 MiB.
WebGPU: 234 → 303 → 1133 MiB → + FP32 2123 / FP16 2645 MiB. TensorRT-RTX: 434 → 1530 → 1906 MiB.
For comparison, PaddleOCR-VL's llama-server peaks at 5.4 GB on the same card (`memory/ai.md`).

## Output parity with the CPU

- WebGPU: recognizer argmax identical on 4,855/4,855 CTC steps of 40 real strips (top score within
  1.5e-4); detector probabilities within 2.1e-5, no pixel crosses the 0.2 threshold; layout rows ≥0.3
  identical (boxes within 0.001 px). The JVM check printed the same layout score as the CPU (0.8923).
- CUDA (TF32 on by default): 4,853/4,855 steps equal, 6 detector pixels flip, boxes within 0.19 px.
- TensorRT-RTX: layout score 0.8934 vs 0.8923.

## Threads, lanes and search workers

- Recognizer on the CPU, one 960 px line: 1 thread 44.7 ms, 2 threads 23.0, 4 threads 12.7. Search
  workers run 1 thread each (2–4 workers), so the pool reads ~11 ms of line per worker-slot at best;
  one GPU process at ~3 ms would index pictures/handwriting about 3–4× faster.
- Two threads on one WebGPU session: correct (no mismatches), no extra throughput (4.0 vs 4.6 ms).

## Integrated graphics

WebGPU on the Radeon 610M (adapterIndex 1): detector 129 ms and layout 1127 ms, about **3× slower
than the CPU**. GPU use has to be measured per machine, not assumed.

## The JVM, with the app's jar

`GpuProbe.java` with `com.microsoft.onnxruntime:onnxruntime:1.32.0` (the CPU jar the app ships):
`OrtEnvironment.registerExecutionProviderLibrary` + `getEpDevices` + `SessionOptions.addExecutionProvider`
loaded the WebGPU plugin (both GPUs listed, the RTX with `Discrete=1` and its PCI bus id) and ran
layout 405.6 → 56.9 ms and the detector 44.8 → 5.5 ms. TensorRT-RTX loaded the same way after
`System.load` of its bundled `libcudart.so.13.5.18` and TensorRT libraries. Dawn prints its warnings
on stderr, never stdout (the search worker's protocol channel).

## What each GPU route costs to ship

| Route | Download | Hardware | Notes |
|---|---|---|---|
| CPU jar (today) | 55.7 MB jar | any | — |
| CUDA EP (`onnxruntime_gpu` jar) | 399 MB jar + CUDA 13 runtime/cuBLAS/cuFFT/cuRAND (1.2 GB) + cuDNN 9 (898 MB) unpacked | NVIDIA, CUDA 13 driver | replaces the jar; consumer machines rarely have cuDNN |
| TensorRT-RTX plugin 0.5.1 | 152 MB (Linux) / 105 MB (Windows) | NVIDIA RTX 30xx and later | registers into the CPU jar; seconds of engine build per model/shape |
| WebGPU plugin 0.6.0 | 7.2 MB (Linux) / 18.1 MB (Windows) | any Vulkan (Linux) / D3D12 (Windows) GPU | registers into the CPU jar; needs ORT ≥ 1.24.4 and `libvulkan.so.1`; the Windows wheel carries a preview D3D12 Agility SDK |

`github.com/microsoft/onnxruntime` answered 404 on 2026-12-02 (the PyPI and Maven artifacts were
available); plugin EPs for TensorRT, AMD and OpenVINO now live under `github.com/onnxruntime`.
