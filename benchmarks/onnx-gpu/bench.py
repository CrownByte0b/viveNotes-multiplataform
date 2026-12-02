"""CPU versus GPU execution providers on the app's own ONNX models (investigation of 2026-12-02).

Run with the interpreter of a venv that has the runtime for the mode (see USAGE.md):

  bench.py run <mode> <model,...> [--json out.json] [--profile]
  bench.py shapes <mode>       text-line runs as the number of distinct widths grows
  bench.py parity <mode>       GPU outputs against the CPU's for lines, detection and layout
  bench.py concurrency <mode>  two threads on one recognizer session

modes:  cpu1 cpu4 cpu12 cuda cuda-exh webgpu webgpu-adapter trtrtx
models: det rec rec-bucket layout uni-small-int8 uni-small-fp32 uni-small-fp16 uni-tiny-int8 uni-base-int8
"""
import ctypes
import glob
import json
import os
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort
from PIL import Image

REPO = Path(__file__).resolve().parents[2]
DERIVED = Path(os.environ.get("VIVE_GPU_BENCH_MODELS", REPO / "build/onnx-gpu-bench/models"))
ANDROID_DEV = os.environ.get("VIVE_ANDROID_DEV_MODELS")  # Android's app/src/debug/assets/ai/dev, for Tiny and Base
PICTURE = Path(os.environ.get("VIVE_GPU_BENCH_PICTURE", REPO / "mytrash/picture-samples/whiteboards/01.webp"))
FORMULA = REPO / "shared/src/jvmTest/resources/ai/unimernet-small-handwriting.png"
SMALL = REPO / "devdb/ai_models/unimernet-small-v1"

MODELS = {
    "det": REPO / "shared/src/jvmMain/resources/ai/pp-ocrv6_small_det.onnx",
    "rec": REPO / "shared/src/jvmMain/resources/ai/pp-ocrv6_small_rec.onnx",
    "layout": REPO / "devdb/ai_models/pp-doclayoutv3-v1/pp-doclayoutv3.onnx",
    "uni-small-int8": (SMALL / "unimernet-small-encoder-int8.onnx", SMALL / "unimernet-small-decoder-int8.onnx"),
    "uni-small-fp32": (DERIVED / "unimernet-small-encoder-fp32.onnx", DERIVED / "unimernet-small-decoder-fp32.onnx"),
    "uni-small-fp16": (DERIVED / "unimernet-small-encoder-fp16.onnx", DERIVED / "unimernet-small-decoder-fp16.onnx"),
}
if ANDROID_DEV:
    MODELS["uni-tiny-int8"] = (Path(ANDROID_DEV) / "unimernet-tiny-encoder-int8.onnx",
                               Path(ANDROID_DEV) / "unimernet-tiny-decoder-int8.onnx")
    MODELS["uni-base-int8"] = (Path(ANDROID_DEV) / "unimernet-base-v1/unimernet-base-encoder-int8.onnx",
                               Path(ANDROID_DEV) / "unimernet-base-v1/unimernet-base-decoder-int8.onnx")

PROFILE = "--profile" in sys.argv
_devices = {}


def plugin_device(ep_name):
    """Registers the plugin EP once and returns its first GPU device."""
    if ep_name not in _devices:
        if ep_name == "WebGpuExecutionProvider":
            import onnxruntime_ep_webgpu as plugin
        else:
            import onnxruntime_ep_nv_tensorrt_rtx as plugin
            # The wheel ships libcudart.so.13.x without its soname link; load it first.
            folder = os.path.dirname(plugin.get_library_path())
            ctypes.CDLL(glob.glob(folder + "/libcudart.so.13*")[0], mode=ctypes.RTLD_GLOBAL)
        # TensorRT-RTX names its devices after the registration name, so register under the EP's own name.
        ort.register_execution_provider_library(plugin.get_ep_name(), plugin.get_library_path())
        found = [d for d in ort.get_ep_devices() if d.ep_name == ep_name]
        for d in found:
            print("  device:", d.ep_name, hex(d.device.vendor_id), hex(d.device.device_id),
                  dict(d.device.metadata), file=sys.stderr)
        _devices[ep_name] = found[0]
    return _devices[ep_name]


def options(threads=4):
    so = ort.SessionOptions()
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    so.intra_op_num_threads = threads
    so.log_severity_level = 3
    if PROFILE:
        so.enable_profiling = True
        so.profile_file_prefix = str(DERIVED.parent / "prof" / "run")
    return so


def session(mode, path):
    path = str(path)
    if mode in ("cpu1", "cpu4", "cpu12"):
        return ort.InferenceSession(path, options(int(mode[3:])), providers=["CPUExecutionProvider"])
    if mode in ("cuda", "cuda-exh"):
        algo = "HEURISTIC" if mode == "cuda" else "EXHAUSTIVE"
        return ort.InferenceSession(path, options(4), providers=[
            ("CUDAExecutionProvider", {"device_id": 0, "cudnn_conv_algo_search": algo}), "CPUExecutionProvider"])
    if mode in ("webgpu", "webgpu-adapter"):
        so = options(4)
        provider_options = {} if mode == "webgpu" else {"adapterIndex": os.environ.get("ADAPTER", "1")}
        so.add_provider_for_devices([plugin_device("WebGpuExecutionProvider")], provider_options)
        return ort.InferenceSession(path, so)
    if mode == "trtrtx":
        so = options(4)
        so.add_provider_for_devices([plugin_device("NvTensorRTRTXExecutionProvider")], {})
        return ort.InferenceSession(path, so)
    raise SystemExit("unknown mode " + mode)


def timed(fn):
    start = time.perf_counter()
    value = fn()
    return value, (time.perf_counter() - start) * 1000


def median_ms(fn, n):
    return statistics.median(timed(fn)[1] for _ in range(n))


def picture():
    return Image.open(PICTURE).convert("RGB")


def det_input():
    """The app's detector input: longest side 960, both sides multiples of 32, BGR, ImageNet mean/std."""
    img = picture()
    w, h = img.size
    r = 960 / max(w, h)
    width, height = max(32, round(w * r / 32) * 32), max(32, round(h * r / 32) * 32)
    a = np.asarray(img.resize((width, height), Image.BILINEAR), dtype=np.float32)[:, :, ::-1] / 255.0
    a = (a - np.array([0.485, 0.456, 0.406], np.float32)) / np.array([0.229, 0.224, 0.225], np.float32)
    return np.ascontiguousarray(a.transpose(2, 0, 1)[None])


def rec_widths():
    rng = np.random.default_rng(7)
    return [320] * 16 + sorted(int(x) for x in rng.integers(321, 1800, 24))


def rec_input(width, bucket=False, top=None):
    """A 48-px strip of the picture, BGR in [-1, 1], zero-padded to the tensor width (as the app pads)."""
    img = picture()
    w, h = img.size
    top = h // 3 if top is None else top
    strip = img.crop((0, top, w, min(h, top + h // 12)))
    resized = min(width, 3200)
    tensor = width if not bucket else min(3200, ((width + 159) // 160) * 160)
    a = np.asarray(strip.resize((resized, 48), Image.BILINEAR), dtype=np.float32)[:, :, ::-1] / 255.0
    t = np.zeros((1, 3, 48, tensor), np.float32)
    t[0, :, :, :resized] = ((a - 0.5) / 0.5).transpose(2, 0, 1)
    return t


def layout_inputs():
    img = picture()
    a = np.asarray(img.resize((800, 800), Image.BICUBIC), dtype=np.float32) / 255.0
    return {"im_shape": np.array([[800, 800]], np.float32),
            "image": np.ascontiguousarray(a.transpose(2, 0, 1)[None]),
            "scale_factor": np.array([[800 / img.size[1], 800 / img.size[0]]], np.float32)}


def formula_pixels():
    """UniMERNet's input as the app builds it: ink crop, fit 192x672, centred on black, mean/std."""
    g = np.asarray(Image.open(FORMULA).convert("L"), dtype=np.float32)
    lo, hi = g.min(), g.max()
    ys, xs = np.nonzero((g - lo) / max(hi - lo, 1) * 255 < 200)
    img = Image.fromarray(g.astype(np.uint8)).crop((xs.min(), ys.min(), xs.max() + 1, ys.max() + 1))
    s = min(192 / img.size[1], 672 / img.size[0])
    width, height = max(1, int(img.size[0] * s)), max(1, int(img.size[1] * s))
    img = img.resize((width, height), Image.BILINEAR)
    out = np.full((192, 672), (0 - 0.7931) / 0.1738, np.float32)
    x0, y0 = (672 - width) // 2, (192 - height) // 2
    out[y0:y0 + height, x0:x0 + width] = (np.asarray(img, np.float32) / 255 - 0.7931) / 0.1738
    return out[None, None]


def empty_cache(decoder, name):
    info = next(x for x in decoder.get_inputs() if x.name == name)
    return np.zeros([d if isinstance(d, int) else 0 for d in info.shape], np.float32)


def uni_decode(encoder, decoder, pixels):
    """Greedy decoding with the cache carried by hand, as OnnxInkRecognitionEngine does."""
    memory, t_encoder = timed(lambda: encoder.run(None, {"pixels": pixels})[0])
    keys, values = empty_cache(decoder, "past_keys"), empty_cache(decoder, "past_values")
    token, ids, steps = 0, [], []
    for _ in range(512):
        (nxt, keys, values), t = timed(lambda: decoder.run(None, {
            "token": np.array([[token]], np.int64), "memory": memory, "past_keys": keys, "past_values": values}))
        steps.append(t)
        token = int(nxt[0])
        if token == 2:
            break
        ids.append(token)
    return ids, t_encoder, steps


def gpu_memory_mib():
    """This process's memory on NVIDIA cards (nvidia-smi), or None elsewhere."""
    try:
        out = subprocess.run(["nvidia-smi", "--query-compute-apps=pid,used_memory", "--format=csv,noheader,nounits"],
                             capture_output=True, text=True).stdout
        for line in out.splitlines():
            pid, mem = [x.strip() for x in line.split(",")]
            if int(pid) == os.getpid():
                return int(mem)
    except (OSError, ValueError):
        pass
    return None


def run(mode, wanted, out_json):
    results = {"mode": mode, "ort": ort.__version__, "models": {}}
    for name in wanted:
        r = {}
        if name == "det":
            s, r["create_ms"] = timed(lambda: session(mode, MODELS["det"]))
            x = det_input()
            r["input"] = list(x.shape)
            _, r["first_ms"] = timed(lambda: s.run(None, {"x": x}))
            r["warm_ms"] = median_ms(lambda: s.run(None, {"x": x}), 20)
        elif name in ("rec", "rec-bucket"):
            s, r["create_ms"] = timed(lambda: session(mode, MODELS["rec"]))
            bucket = name == "rec-bucket"
            xs = [rec_input(w, bucket) for w in rec_widths()]
            r["lines"], r["distinct_shapes"] = len(xs), len({x.shape for x in xs})
            for k in (1, 2, 3):
                _, r[f"pass{k}_ms"] = timed(lambda: [s.run(None, {"x": x}) for x in xs])
            r["per_line_warm_ms"] = r["pass3_ms"] / len(xs)
            rng = np.random.default_rng(99)
            fresh = [rec_input(int(w), bucket) for w in rng.integers(321, 1800, 24)]
            _, r["fresh_widths_ms"] = timed(lambda: [s.run(None, {"x": x}) for x in fresh])
            r["fresh_per_line_ms"] = r["fresh_widths_ms"] / len(fresh)
        elif name == "layout":
            s, r["create_ms"] = timed(lambda: session(mode, MODELS["layout"]))
            feeds = layout_inputs()
            _, r["first_ms"] = timed(lambda: s.run(None, feeds))
            r["warm_ms"] = median_ms(lambda: s.run(None, feeds), 10)
        elif name.startswith("uni-"):
            if name not in MODELS:
                print(name, "skipped: set VIVE_ANDROID_DEV_MODELS", file=sys.stderr)
                continue
            encoder_path, decoder_path = MODELS[name]
            encoder, t1 = timed(lambda: session(mode, encoder_path))
            decoder, t2 = timed(lambda: session(mode, decoder_path))
            r["create_ms"] = t1 + t2
            px = formula_pixels()
            (ids, _, _), r["first_formula_ms"] = timed(lambda: uni_decode(encoder, decoder, px))
            r["tokens"], r["ids"] = len(ids), ids
            runs = []
            for _ in range(5):
                (again, te, st), total = timed(lambda: uni_decode(encoder, decoder, px))
                runs.append((total, te, statistics.median(st), len(st), again == ids))
            runs.sort()
            total, te, step, n, same = runs[len(runs) // 2]
            r.update(warm_formula_ms=total, encoder_ms=te, decoder_step_ms=step, decoder_steps=n,
                     same_tokens_as_first=same)
        r["gpu_mem_mib_after"] = gpu_memory_mib()
        results["models"][name] = r
        print(name, json.dumps({k: (round(v, 1) if isinstance(v, float) else v) for k, v in r.items() if k != "ids"}),
              flush=True)
    if out_json:
        Path(out_json).write_text(json.dumps(results, indent=1))


def shapes(mode):
    s = session(mode, MODELS["rec"])

    def one(x):
        return timed(lambda: s.run(None, {"x": x}))[1]

    for n in (5, 10, 15, 20, 30):
        xs = [rec_input(320 + 48 * i) for i in range(n)]
        first = [one(x) for x in xs]
        for _ in range(2):
            for x in xs:
                one(x)
        warm = [one(x) for _ in range(3) for x in xs]
        print(f"{mode} {n:2d} distinct widths: first sight median {statistics.median(first):6.1f} ms, "
              f"cycling warm median {statistics.median(warm):5.1f} ms")
    new = [rec_input(2000 + 8 * i) for i in range(10)]
    print(f"{mode} 10 brand-new widths: median {statistics.median(one(x) for x in new):.1f} ms")


def parity(mode):
    def cpu(path):
        return ort.InferenceSession(str(path), options(4), providers=["CPUExecutionProvider"])

    img = picture()
    strips = [rec_input(320 + (k * 37) % 1400, top=int(img.size[1] * (0.05 + 0.9 * k / 40))) for k in range(40)]
    c, g = cpu(MODELS["rec"]), session(mode, MODELS["rec"])
    steps = same = 0
    worst = 0.0
    for x in strips:
        a, b = c.run(None, {"x": x})[0][0], g.run(None, {"x": x})[0][0]
        steps += a.shape[0]
        same += int((a.argmax(1) == b.argmax(1)).sum())
        worst = max(worst, float(np.abs(a.max(1) - b.max(1)).max()))
    print(f"{mode} rec: argmax equal on {same}/{steps} steps, worst top-score delta {worst:.2e}")
    x = det_input()
    a, b = cpu(MODELS["det"]).run(None, {"x": x})[0], session(mode, MODELS["det"]).run(None, {"x": x})[0]
    print(f"{mode} det: max |probability diff| {np.abs(a - b).max():.2e}, "
          f"pixels flipping at the 0.2 threshold: {int(((a > 0.2) != (b > 0.2)).sum())} of {a.size}")
    f = layout_inputs()
    a, b = cpu(MODELS["layout"]).run(None, f)[0], session(mode, MODELS["layout"]).run(None, f)[0]
    ka, kb = a[a[:, 1] >= 0.3], b[b[:, 1] >= 0.3]
    delta = np.abs(ka[:, 2:6] - kb[:, 2:6]).max() if len(ka) == len(kb) else "n/a"
    print(f"{mode} layout: rows >= 0.3 cpu {len(ka)} gpu {len(kb)}, classes equal "
          f"{sorted(ka[:, 0].tolist()) == sorted(kb[:, 0].tolist())}, max box delta {delta} px")


def concurrency(mode):
    s = session(mode, MODELS["rec"])
    xs = [rec_input(w) for w in (320, 480, 640, 800, 960, 1120)]
    ref = [s.run(None, {"x": x})[0] for x in xs]
    for _ in range(2):
        for x in xs:
            s.run(None, {"x": x})
    _, t = timed(lambda: [s.run(None, {"x": x}) for _ in range(5) for x in xs])
    sequential = t / 30
    mismatches = []

    def worker(k):
        for i in range(30):
            j = (i + k) % len(xs)
            if not np.allclose(s.run(None, {"x": xs[j]})[0], ref[j], atol=1e-3):
                mismatches.append(j)

    threads = [threading.Thread(target=worker, args=(k,)) for k in range(2)]
    _, t = timed(lambda: ([th.start() for th in threads], [th.join() for th in threads]))
    print(f"{mode}: sequential {sequential:.1f} ms/line | two threads on one session {t / 60:.1f} ms/line, "
          f"mismatches {len(mismatches)}")


if __name__ == "__main__":
    command, mode = sys.argv[1], sys.argv[2]
    if mode.startswith("cuda"):
        ort.preload_dlls()  # CUDA 13 / cuDNN 9 from the nvidia-* wheels
    if command == "run":
        out = sys.argv[sys.argv.index("--json") + 1] if "--json" in sys.argv else None
        run(mode, sys.argv[3].split(","), out)
    elif command == "shapes":
        shapes(mode)
    elif command == "parity":
        parity(mode)
    elif command == "concurrency":
        concurrency(mode)
    else:
        raise SystemExit(__doc__)
