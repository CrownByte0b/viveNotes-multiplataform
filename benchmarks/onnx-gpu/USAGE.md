# Rerunning the ONNX GPU measurements

Opt-in investigation tools. They read the bundled OCR models, `devdb/ai_models` (PP-DocLayoutV3,
UniMERNet Small) and a picture from the gitignored samples; they never touch a user profile or
change model pins. Results print one JSON line per model.

## Runtimes (scratch venvs, not part of the build)

```sh
V=build/onnx-gpu-bench            # gitignored
uv venv -p 3.13 $V/ortgpu         # CUDA EP: ~2.4 GB with CUDA 13 + cuDNN 9 wheels
uv pip install -p $V/ortgpu/bin/python "onnxruntime-gpu[cuda,cudnn]==1.32.0" numpy pillow onnx onnxconverter-common
uv venv -p 3.13 $V/ortplug        # CPU ORT + plugin EPs (WebGPU 7 MB, TensorRT-RTX 152 MB)
uv pip install -p $V/ortplug/bin/python "onnxruntime==1.32.0" "onnxruntime-ep-webgpu==0.6.0" \
    "onnxruntime-ep-nv-tensorrt-rtx-cu13==0.5.1" numpy pillow
```

GPU-style UniMERNet stand-ins (same architecture, INT8 weights dequantized):

```sh
mkdir -p $V/models
for p in encoder decoder; do
  $V/ortgpu/bin/python -I benchmarks/onnx-gpu/dequantize.py \
    devdb/ai_models/unimernet-small-v1/unimernet-small-$p-int8.onnx $V/models/unimernet-small-$p-fp32.onnx
  $V/ortgpu/bin/python -I benchmarks/onnx-gpu/to_fp16.py \
    $V/models/unimernet-small-$p-fp32.onnx $V/models/unimernet-small-$p-fp16.onnx
done
```

## Runs

```sh
B=benchmarks/onnx-gpu/bench.py
$V/ortplug/bin/python -I $B run cpu4 det,rec,layout,uni-small-int8,uni-small-fp32 --json out-cpu4.json
$V/ortgpu/bin/python  -I $B run cuda det,rec,rec-bucket,layout,uni-small-int8,uni-small-fp32,uni-small-fp16
$V/ortplug/bin/python -I $B run webgpu det,rec,rec-bucket,layout,uni-small-int8,uni-small-fp32,uni-small-fp16
ADAPTER=1 $V/ortplug/bin/python -I $B run webgpu-adapter det,layout    # another Dawn adapter (here the iGPU)
$V/ortplug/bin/python -I $B run trtrtx det,rec,rec-bucket,layout,uni-small-fp16
$V/ortgpu/bin/python  -I $B shapes cuda          # also: parity <mode>, concurrency <mode>
```

`VIVE_ANDROID_DEV_MODELS=<Android app/src/debug/assets/ai/dev>` adds `uni-tiny-int8` and
`uni-base-int8`; `VIVE_GPU_BENCH_PICTURE` replaces the whiteboard picture; `VIVE_GPU_BENCH_MODELS`
moves the stand-ins. Run one benchmark at a time on an idle machine, and close other GPU users.

## JVM check with the app's jar

```sh
J=$(ls ~/.gradle/caches/modules-2/files-2.1/com.microsoft.onnxruntime/onnxruntime/1.32.0/*/onnxruntime-1.32.0.jar)
P=$V/ortplug/lib/python3.13/site-packages
java --enable-native-access=ALL-UNNAMED -cp "$J" benchmarks/onnx-gpu/GpuProbe.java \
  $P/onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so WebGpuExecutionProvider \
  devdb/ai_models/pp-doclayoutv3-v1/pp-doclayoutv3.onnx shared/src/jvmMain/resources/ai/pp-ocrv6_small_det.onnx
```

TensorRT-RTX: pass its library, `NvTensorRTRTXExecutionProvider`, the two models, then the
wheel's `libcudart.so.13.*`, `libtensorrt_rtx.so.1.*` and `libtensorrt_onnxparser_rtx.so.1.*` to
preload.
