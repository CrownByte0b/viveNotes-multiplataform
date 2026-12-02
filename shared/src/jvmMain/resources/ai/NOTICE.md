# On-device recognition and math artifacts

viveNotes includes or downloads the following machine-learning artifacts for offline recognition.
The desktop bundles PP-OCRv6 Small for text and downloads formula models and, when asked, a picture
layout model. Legacy PP-OCRv5 assets are retained only in Android compatibility test resources and
are not shipped in the app.

## PP-OCRv6 Small

- Upstream project: <https://github.com/PaddlePaddle/PaddleOCR>
- Upstream models: <https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec> and
  <https://huggingface.co/PaddlePaddle/PP-OCRv6_small_det>
- ONNX artifacts and dictionary: <https://github.com/GreatV/oar-ocr/releases/tag/v0.7.0>
- License: Apache License 2.0, Copyright PaddlePaddle Authors
- Bundled recognizer `pp-ocrv6_small_rec.onnx`, 21,159,378 bytes, SHA-256:
  `5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634`
- Bundled detector `pp-ocrv6_small_det.onnx`, 9,880,512 bytes, SHA-256:
  `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e`
- Bundled dictionary `ppocrv6_dict.txt`, 74,947 bytes, SHA-256:
  `b5f2bfe2bdd9448429e3e82b51c789775d9b42f2403d082b00662eb77e401c5d`

## en_PP-OCRv5_mobile_rec

- Android compatibility test fixtures only.
- Upstream model: <https://huggingface.co/PaddlePaddle/en_PP-OCRv5_mobile_rec>
- ONNX conversion: <https://github.com/GreatV/oar-ocr>
- License: Apache License 2.0
- Test graph SHA-256:
  `8307465d3c9ef2ba4055c3bd0be55aafe11f518630212b7598b70ccb376028ac`
- Test dictionary SHA-256:
  `e025a66d31f327ba0c232e03f407ae8d105e1e709e7ccb3f408aa778c24e70d6`

## PP-OCRv5_mobile_det

- Android compatibility test fixture only.
- Upstream model: <https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det>
- ONNX conversion: <https://github.com/GreatV/oar-ocr>
- ONNX download: <https://github.com/GreatV/oar-ocr/releases/tag/v0.3.0>
- License: Apache License 2.0
- Test graph SHA-256:
  `1eb7b4f7ab657ebd1c66d5f79bca7497f29768a2e3c15e52daecbba1a8e4a039`

## UniMERNet-T

- Upstream model: <https://huggingface.co/wanderkid/unimernet_tiny>
- Upstream project: <https://github.com/opendatalab/UniMERNet>
- License: Apache License 2.0
- ONNX conversion and int8 weight quantization: `simulations/formula-models` in the viveNotes
  Android repository
- ONNX download: <https://github.com/AquilaIgnis/viveNotes/releases/tag/models-unimernet-tiny-v1>
- Tokenizer: shared with PP-FormulaNet-S, byte-identical apart from a trailing newline
- Downloaded encoder SHA-256:
  `cf6cc98a54c97254adee4e251f56af2da045062503663b001a254303dab2aa97`
- Downloaded decoder SHA-256:
  `b765a9c522f43cff7dcc6379e9c39dfc441d6ee189822cb71be8f5e7cd703a69`

## UniMERNet Small

- Upstream model: <https://huggingface.co/wanderkid/unimernet_small>
- Source revision: `82cb85440138c2038680fca410c8f70bb7343d6d`
- Upstream project: <https://github.com/opendatalab/UniMERNet>
- License: Apache License 2.0
- ONNX conversion and INT8 MatMul/Gather weight quantization: `tools/unimernet/` in this repository
- ONNX and tokenizer download:
  <https://github.com/AquilaIgnis/viveNotes/releases/tag/models-unimernet-small-v1>
- Downloaded encoder SHA-256:
  `4982c38cbed338e5bdc24420322128c63bef7199415eb8662c74a32fbdf665d8`
- Downloaded decoder SHA-256:
  `6fb715a5e9b840b0e4b8f9cb98dbe815f5563c18c49ed8938d630e145820140e`
- Downloaded tokenizer SHA-256:
  `02c318d9cfa95bf323371762b8f838a82709530274d36dba6eca880f0add6cc4`

## UniMERNet Base

- Downloaded only when the user asks (Settings → Models)
- Upstream model: <https://huggingface.co/wanderkid/unimernet_base>
- Source revision: `af898d48ebb1765cd3511d88f5d5f7c92279c731`
- Upstream project: <https://github.com/opendatalab/UniMERNet>
- License: Apache License 2.0
- ONNX conversion and INT8 MatMul/Gather weight quantization: `simulations/formula-models/unimernet`
  in the viveNotes Android repository
- ONNX and tokenizer download:
  <https://github.com/AquilaIgnis/viveNotes/releases/tag/models-unimernet-base-v1>
- Downloaded encoder SHA-256:
  `fdef71244c267e49e358d8c82ac417ffa8ec0ef39c897454a7fd867232c3edb4`
- Downloaded decoder SHA-256:
  `9acc9f8fa8856bd9de6835c32b93983ac29bd2603f23eac182661f452ba5e218`
- Tokenizer: UniMERNet Small's, byte-identical (same SHA-256 as above)

## PP-FormulaNet-S

- Upstream model: <https://huggingface.co/PaddlePaddle/PP-FormulaNet-S>
- ONNX conversion and tokenizer: <https://github.com/GreatV/oar-ocr>
- ONNX download: <https://github.com/GreatV/oar-ocr/releases/tag/v0.3.0>
- Byte-identical tokenizer mirror:
  <https://huggingface.co/PaddlePaddle/PP-FormulaNet-L_safetensors>
- License: Apache License 2.0
- Downloaded graph SHA-256:
  `0ee32c7bfbd9e586364f89f71860476ccb5334e35674a61f3df5e0553d6a6dcc`
- Downloaded tokenizer SHA-256:
  `2811d82701ec97c192fa256aa2b4516929373870ae660326cc5b1dc879b95ff2`

## PP-DocLayoutV3

- Convert to text's layout model, downloaded only when the user asks (Settings → Models, or the
  first conversion)
- Upstream project: <https://github.com/PaddlePaddle/PaddleOCR> (layout module of PaddleOCR-VL-1.5)
- Upstream model: <https://huggingface.co/PaddlePaddle/PP-DocLayoutV3>
- ONNX download, PaddlePaddle's own export:
  <https://huggingface.co/PaddlePaddle/PP-DocLayoutV3_onnx>, revision
  `46bbdf188bb0a772c08aed74882ce7e51a8f1ea6`
- License: Apache License 2.0, Copyright PaddlePaddle Authors
- Downloaded graph `pp-doclayoutv3.onnx`, 130,502,049 bytes, SHA-256:
  `45bf71750b00739a41fc209f132eb104a4d6b5bb29483c9078164d8b87cf28ba`

## PaddleOCR-VL-1.6

- Convert to text's reader on the graphics card, downloaded only when the user asks (Settings →
  Models → Multimodal), together with the llama.cpp runtime below
- Upstream project: <https://github.com/PaddlePaddle/PaddleOCR>
- Upstream model: <https://huggingface.co/PaddlePaddle/PaddleOCR-VL-1.6>
- GGUF download, PaddlePaddle's own: <https://huggingface.co/PaddlePaddle/PaddleOCR-VL-1.6-GGUF>,
  revision `511b09642bb324401f15f97cc23bc67e8f0a291d`
- License: Apache License 2.0, Copyright PaddlePaddle Authors
- Downloaded language model `PaddleOCR-VL-1.6-GGUF.gguf`, 935,769,056 bytes, SHA-256:
  `f3ae46ec885050acf4b3d31944431e1fd90d50664fb09126af4a3c050ba14ee8`
- Downloaded vision projector `PaddleOCR-VL-1.6-GGUF-mmproj.gguf`, 881,770,560 bytes, SHA-256:
  `204d757d7610d9b3faab10d506d69e5b244e32bf765e2bab2d0167e65e0a058a`

## llama.cpp

- The runtime PaddleOCR-VL runs on: llama.cpp's own release build `b12823` with the Vulkan backend,
  downloaded with PaddleOCR-VL and started by the app on a loopback port while pictures are read
- Project: <https://github.com/ggml-org/llama.cpp>
- Linux download `llama-b12823-bin-ubuntu-vulkan-x64.tar.gz`, 37,325,308 bytes, SHA-256:
  `760732581b5034f459810c582f7271cb931c392f34f46b237697d11369a117a7`
- Windows download `llama-b12823-bin-win-vulkan-x64.zip`, 39,353,699 bytes, SHA-256:
  `57f0d96e28222142112cd47e49b6c3519b0df692caa837e2f7239456f1781110`
- License: MIT License, Copyright (c) 2023-2026 The ggml authors. The archive carries the full text
  in its `LICENSE` file.

## ONNX Runtime

- Project: <https://github.com/microsoft/onnxruntime>
- Desktop package: `com.microsoft.onnxruntime:onnxruntime:1.32.0`
- License: MIT

## ONNX Runtime WebGPU execution provider

- The runtime that lets the ONNX models run on the graphics card, downloaded only when the user
  asks for it and loaded by ONNX Runtime as a plugin
- Package: `onnxruntime-ep-webgpu` 0.6.0, Microsoft's build as published on PyPI:
  <https://pypi.org/project/onnxruntime-ep-webgpu/0.6.0/>
- Linux x86-64 download `onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_x86_64.whl`,
  7,244,584 bytes, SHA-256:
  `791d991f2779ae23cdd273d4689413e798080cfa4b736012ec53da8cd14a7c79`
- Linux ARM64 download `onnxruntime_ep_webgpu-0.6.0-py3-none-manylinux_2_28_aarch64.whl`,
  6,404,194 bytes, SHA-256:
  `974d8d2cdc280bdb962ef19a306e5bd98ed17bfdfd40c8f540010fb48283740a`
- Windows x64 download `onnxruntime_ep_webgpu-0.6.0-py3-none-win_amd64.whl`, 18,122,790 bytes,
  SHA-256: `00853e242f74f4b9072e1620bce9222547c2f988265eb674b5749680c8d62fb9`
- License: MIT License, Copyright (c) Microsoft Corporation. The package carries the full text in
  `onnxruntime_ep_webgpu-0.6.0.dist-info/licenses/LICENSE`, and ONNX Runtime's third-party notices,
  Dawn's among them, in `ThirdPartyNotices.txt` beside it.
- The Windows package also carries Microsoft's build of the DirectX Shader Compiler,
  `dxcompiler.dll` 1.8.2502.8 (<https://github.com/microsoft/DirectXShaderCompiler>, University of
  Illinois/NCSA Open Source License), and the Direct3D 12 Agility SDK 1.721.3 preview runtime in
  `D3D12/` (<https://aka.ms/directx12agility>), under Microsoft's preview license terms for DirectX,
  which are time-limited. The plugin turns to the Agility SDK only when Windows' Developer Mode is on.

## Math engine

Installed on request from Settings → Models by [uv](https://github.com/astral-sh/uv) (MIT or
Apache-2.0), which the app runs but does not include. The versions are pinned by
`math-engine/uv.lock` and `math-engine/.python-version`:

- CPython 3.13.15 — Python Software Foundation License; uv installs the
  [python-build-standalone](https://github.com/astral-sh/python-build-standalone) build
- SymPy 1.14.0 — BSD 3-Clause License
- mpmath 1.3.0 — BSD 3-Clause License
- antlr4-python3-runtime 4.11.1 — BSD 3-Clause License

The files are used locally. viveNotes does not upload ink, pictures, formulas or results.
