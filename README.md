# AraDocKit (`v0.5.0` Beta)

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache%202.0-315D91?style=flat-square)](LICENSE)
[![PyPI](https://img.shields.io/pypi/v/aradockit?style=flat-square&logo=pypi&logoColor=white)](https://pypi.org/project/aradockit/)
[![Status: Beta](https://img.shields.io/badge/Status-v0.5.0%20Beta-blue?style=flat-square)](https://github.com/tahadeab-ai/aradockit/releases/tag/v0.5.0)
[![Python 3.10+](https://img.shields.io/badge/Python-3.10%2B-3776AB?style=flat-square&logo=python&logoColor=white)](pyproject.toml)
[![CI](https://github.com/tahadeab-ai/aradockit/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/tahadeab-ai/aradockit/actions/workflows/ci.yml)

**Offline-first Arabic & bilingual document extraction SDK with calibrated confidence and abstention instead of hallucination** — powered by [`tahadhiab/aradegdoc-vlm-gguf`](https://huggingface.co/tahadhiab/aradegdoc-vlm-gguf) (`v2.1.1` & `v2.0.1`).

> **Status:** Reference SDK **Beta**. Designed for local offline workflows, evaluation harnesses, and prototyping. Not yet positioned as production-ready.

---

**Model benchmark.** AraDegDoc-Bench evaluates extraction quality. The `test_paired` KV-F1 of 0.8871 and Overall OE of 0.0141 below belong to AraDegDoc-VLM v2.0.1.

**SDK runtime.** The Python SDK validates each response, computes confidence and records `latency_ms` for that extraction. The Android APK size describes the download. These figures do not establish phone inference speed, memory use or quantized-model accuracy.

## Why AraDocKit?

Most OCR/VLM wrappers guess values on blurry, smudged, or occluded receipts. AraDocKit wraps the canonical **11-field + `line_items` Pydantic v2 schema** and **prompt template** from [`AraDegDoc-Bench`](https://github.com/tahadeab-ai/aradegdoc-bench) and returns:

- **Strict JSON validation** (`"OTHER"` currency rule, Gregorian `date_iso`, preserved `٠-٩` vs `0-9` digits)
- **Calibrated document & per-field confidence** (`[0.0, 1.0]`)
- **Explicit abstention** (`abstain=True`, `abstained_fields=[...]`) when confidence falls below threshold, schema fails, or all core fields are illegible
- **Zero C++ build required on Windows/macOS/Linux** via local `llama-server` or `Ollama` HTTP backends, plus a deterministic `MockBackend` for CI

---

## SDK Architecture

```mermaid
flowchart LR
    Img["Document Image (Receipt / Scan)"] --> SDK["AraDocKit SDK (Pydantic v2 Schema)"]
    SDK --> Backend["Local Backend (llama-server / Ollama / Mock)"]
    Backend --> Cal["Calibrated Confidence & Abstention Gate"]
    Cal --> Out["Validated 11-Field JSON + line_items"]
```

## Python Quickstart

```python
from aradockit import extract

result = extract("receipt.jpg", backend="llama-server", version="v2.1.1")
print(result.json)              # Canonical 11-field + line_items dict (null for abstained)
print(result.confidence)        # Calibrated score in [0.0, 1.0]
print(result.abstain)           # True if below threshold, invalid schema, or all-null
print(result.abstained_fields)  # e.g. ["handwritten_note"]
```

No GGUF weights are downloaded on import or during tests. Run offline immediately with `backend="mock"`:

```python
from aradockit import extract

result = extract("receipt.jpg", backend="mock", mock_scenario="clean")
print(result.to_dict())
```

---
### Field-level abstention

Suppose a receipt total is legible but the date is smudged. This illustrative excerpt shows the corresponding result fields when the rest of the document passes the confidence threshold.

```json
{
  "json": {
    "currency": "SAR",
    "total_raw": "125.00",
    "total_numeric": 125.00,
    "date_iso": null
  },
  "abstained_fields": ["date_iso"],
  "abstain": false
}
```

The missing date stays `null`. The top-level `abstain` flag applies to the whole document, so the caller can still use the total.


## CLI Quickstart

```bash
pip install aradockit
# or from GitHub:
pip install git+https://github.com/tahadeab-ai/aradockit.git
```

### CLI Quickstart

```bash
# Show SDK metadata & ecosystem links
aradockit info

# List verified GGUF artifacts & HF URLs (no download)
aradockit models --version v2.1.1

# Offline mock extraction
aradockit extract receipt.png --backend mock --pretty

# Lazy download weights ONLY when you are ready (~1.23 GiB)
aradockit download --quant Q4_K_M --version v2.1.1
```

### Running with local `llama-server` or `Ollama`

- **`llama-server` (recommended, OpenAI-compatible):**
  ```bash
  llama-server -m aradegdoc-vlm-Q4_K_M.gguf --mmproj mmproj-aradegdoc-vlm-f16.gguf --port 8080
  aradockit extract receipt.png --backend llama-server --url http://127.0.0.1:8080 --pretty
  ```
- **`Ollama`:**
  ```bash
  ollama create aradegdoc-vlm -f Modelfile
  aradockit extract receipt.png --backend ollama --url http://127.0.0.1:11434 --pretty
  ```

Both built-in Python HTTP backends disable ambient proxy and environment certificate overrides on the default HTTPX transport. A caller-supplied transport controls its own routing and trust policy. Configure only a trusted local or LAN endpoint; HTTP on a LAN is not encrypted. When skipping preprocessing with llama-server, provide JPEG, PNG, or WebP bytes; the data URI follows the detected image header. Header identification is not full image-integrity validation.

---

## Upstream model benchmarks (AraDegDoc-Bench)

<p align="center">
  <img src="assets/v2_1_1_benchmark_overview.png" alt="AraDegDoc-Bench v2.1.1 Overview" width="92%" />
</p>

<p align="center">
  <img src="assets/degradation_curves.png" alt="Paired L0-L3 Degradation Curves" width="48%" />
  <img src="assets/abstention_tradeoff.png" alt="Abstention vs Over-Extraction Trade-off" width="48%" />
</p>

All scores below are reproduced verbatim from [`tahadeab-ai/aradegdoc-bench`](https://github.com/tahadeab-ai/aradegdoc-bench) (`test_paired`):

| Model | Split | KV-F1 | Over-Ext (Overall) | False Abstention | Numeral Script Err |
| --- | --- | --- | --- | --- | --- |
| `tahadhiab/aradegdoc-vlm` | `test_paired` | **0.8871** | **0.0141** | **0.0129** | **0.0000** |
| `tahadhiab/aradegdoc-vlm` | `test_paired_L2_L3` | 0.8175 | 0.0188 | 0.0323 | 0.0000 |
| `numind/NuExtract3` | `test_paired` | 0.5544 | 0.4051 | 0.0450 | 0.0678 |
| `Qwen/Qwen3.5-2B` (Base) | `test_paired` | 0.4304 | 0.4359 | 0.1382 | 0.2142 |
| `Qwen/Qwen3-VL-4B-Instruct` | `test_paired` | 0.2835 | 0.2513 | 0.1773 | 0.2037 |
| `pytesseract-ara+eng` | `test_paired` | 0.3003 | 0.0000 | 0.7264 | 0.0000 |

### Real-Domain Transfer (`test_real`)

| Model | LedgerLens KV-F1 (n=100) | LedgerLens OE | CORU KV-F1 (n=50) | CORU OE |
| --- | --- | --- | --- | --- |
| `tahadhiab/aradegdoc-vlm` | **0.9688** [0.9500, 0.9838] | **0.0000** | 0.2430 [0.2014, 0.2850] | 0.4753 |
| `numind/NuExtract3` | 0.6756 [0.6667, 0.6844] | 0.6667 | 0.2141 [0.1860, 0.2411] | 0.6965 |
| `Qwen/Qwen3.5-2B` (Base) | 0.5760 [0.5563, 0.5931] | 0.6333 | 0.1983 [0.1636, 0.2311] | 0.5929 |
| `pytesseract-ara+eng` | 0.3298 [0.3178, 0.3409] | 0.1433 | 0.0833 [0.0301, 0.1376] | **0.0729** |

---

## Android / Kotlin Quickstart (`android/aradockit-core` & `android/sample-app`)

AraDocKit ships a standalone Kotlin/JVM library module (`com.tahadeab.aradockit`) **plus** a lean, bilingual (**AR/EN + RTL**) Material 3 Android Reference App (`android/sample-app/`) built cleanly in GitHub Actions with **zero bundled weights**:

- **Screen 1 — Extract:** Camera / Gallery / Demo, Mode selector (`Demo`, `Local LAN`, `Offline`), calibrated confidence %, abstention banner, per-field badges, Copy / Share JSON.
- **Screen 2 — Models & Updates:** Resilient OTA model download manager (HTTP `Range` pause/resume, streaming `SHA-256` verification, delete/storage tracking) backed by `edge-modelops-registry` (`model-v1.0.4`), plus GitHub Releases self-updater.
- **APK Downloads:** Built automatically on GitHub Actions (`Android APK Build` workflow / [Releases](https://github.com/tahadeab-ai/aradockit/releases)).

```kotlin
import com.tahadeab.aradockit.AraDocExtractor
import com.tahadeab.aradockit.MockInferenceBackend

val extractor = AraDocExtractor(backend = MockInferenceBackend())
val result = extractor.extract(imageBytes)
println("confidence=${result.confidence}, abstain=${result.abstain}, currency=${result.json["currency"]}")
```

### Verified OTA Artifacts (`edge-modelops-registry` `model-v1.0.5`, HF `v2.1.1`)

| Artifact | Role | Size (bytes) | SHA-256 |
| --- | --- | ---: | --- |
| `aradegdoc-vlm-2b-Q4_K_M.gguf` | `weights` | `1,285,213,152` | `8ff02f88297a98277fcdd1e24de189a2dc4374ab64f7a30d8d6e8e8523de0839` |
| `aradegdoc-vlm-2b-Q8_0.gguf` | `weights` | `2,012,015,584` | `f9a2c78718c2ddff6e3718b4db5590aad0edfffaf78aa6b10feead49da883c22` |
| `mmproj-aradegdoc-vlm-2b-f16.gguf` | `mmproj` | `668,226,592` | `b556f18de1239d806dd91fea86df385d17951a682e6455e5b1e75554c7eb1bf2` |
| `aradegdoc-vlm-2b-lora-f16.gguf` | `lora` | `21,837,184` | `61f3a0abcfd73453395ae7f91afa4645cdab778f361d21833ebd74c166f32426` |

---

## Ecosystem

| Component | Link | Version / Notes |
| --- | --- | --- |
| **Python SDK (`PyPI`)** | https://pypi.org/project/aradockit/ | `pip install aradockit` (`v0.4.0`) |
| **SDK + Bilingual Android App** | https://github.com/tahadeab-ai/aradockit | Thin APK (`15.53 MiB`): [v0.4.0 Release](https://github.com/tahadeab-ai/aradockit/releases/tag/v0.4.0) |
| **Benchmark & Technical Report** | https://github.com/tahadeab-ai/aradegdoc-bench | [`v2.1.1` Release + PDF](https://github.com/tahadeab-ai/aradegdoc-bench/releases/tag/v2.1.1) |
| **OTA Model Registry** | https://github.com/tahadeab-ai/edge-modelops-registry | [`model-v1.0.4`](https://github.com/tahadeab-ai/edge-modelops-registry/releases/tag/model-v1.0.4) |
| **HF Model (FP16 LoRA)** | https://huggingface.co/tahadhiab/aradegdoc-vlm | `v2.1.1`, `v2.0.1` tagged |
| **HF GGUF / Ollama / Mobile LoRA** | https://huggingface.co/tahadhiab/aradegdoc-vlm-gguf | `1,407+` downloads (`v2.1.1`, `v2.0.1`) |
| **HF Dataset** | https://huggingface.co/datasets/tahadhiab/aradegdoc-bench | `3,130` samples (`v2.1.0`, `v2.0.1`) |
| **HF Live Demo Space** | https://huggingface.co/spaces/tahadhiab/aradegdoc-demo | Interactive Gradio demo |

---

## Roadmap

- **v0.1.0 (Current Beta):** Python SDK, `llama-server` / `Ollama` / `MockBackend`, calibrated confidence & abstention, lazy HF GGUF registry.
- **Phase 2:** Android Kotlin/JNI wrapper using the `20.83 MiB` mobile LoRA GGUF (`aradegdoc-vlm-lora-mobile.gguf`) + `edge-modelops-registry` integration.

---

## Author & Citation

**Taha Mohammed Mohammed Saleh Dhiab** — `tahadeab60@gmail.com` · [GitHub](https://github.com/tahadeab-ai) · [Hugging Face](https://huggingface.co/tahadhiab) · [LinkedIn](https://www.linkedin.com/in/taha-dhiab)

```bibtex
@misc{dhiab2026aradegdoc,
  title  = {AraDegDoc-Bench: Abstention-Calibrated Structured JSON Extraction for Degraded Bilingual Arabic Documents},
  author = {Dhiab, Taha Mohammed Mohammed Saleh},
  year   = {2026},
  url    = {https://github.com/tahadeab-ai/aradegdoc-bench}
}
```

## License

Apache License 2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
