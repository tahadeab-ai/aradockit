"""Offline tests for extract(), backends (via MockTransport), and CLI."""

from __future__ import annotations

import base64
import io
import json
import math
from pathlib import Path

import httpx
import pytest
from PIL import Image

from aradockit import extract
from aradockit.backends import LlamaServerBackend, OllamaBackend
from aradockit.cli import main as cli_main
from aradockit.models import list_artifacts
from aradockit.schema import SCALAR_DOC_FIELDS


def _encoded_image(fmt: str = "PNG") -> bytes:
    with io.BytesIO() as buf:
        Image.new("RGB", (64, 64), color="white").save(buf, format=fmt)
        return buf.getvalue()


def _make_sample_image(path: Path) -> Path:
    img = Image.new("RGB", (64, 64), color=(255, 255, 255))
    img.save(path, format="PNG")
    return path


def test_extract_accepts_path_pil_and_bytes(tmp_path: Path) -> None:
    img_path = _make_sample_image(tmp_path / "receipt.png")
    img_pil = Image.open(img_path)
    img_bytes = img_path.read_bytes()

    for source in (img_path, img_pil, img_bytes):
        res = extract(source, backend="mock", version="v2.1.1")
        assert res.schema_valid is True
        assert res.abstain is False
        assert res.model_version == "v2.1.1"
        assert res.backend == "mock"
        assert res.to_dict()["json"]["currency"] == "YER"


def test_llama_server_backend_payload_and_logprobs() -> None:
    captured: dict[str, object] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["url"] = str(request.url)
        captured["body"] = json.loads(request.content.decode("utf-8"))
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "message": {"content": '{"doc_type":"receipt","currency":"SAR"}'},
                        "logprobs": {"content": [{"logprob": -0.05}, {"logprob": -0.05}]},
                    }
                ]
            },
        )

    backend = LlamaServerBackend(
        base_url="http://127.0.0.1:8080",
        transport=httpx.MockTransport(handler),
    )
    resp = backend.infer(_encoded_image(), "extract please")
    assert captured["url"] == "http://127.0.0.1:8080/v1/chat/completions"
    assert "messages" in captured["body"]
    assert resp.backend == "llama-server"
    assert resp.mean_logprob == -0.05
    assert '"currency":"SAR"' in resp.raw_text


def _llama_logprob_backend(logprobs: dict[str, object]) -> LlamaServerBackend:
    """Return one synthetic, otherwise valid document with controlled metadata."""
    document = {
        "doc_type": "receipt",
        "vendor_or_org": "Synthetic shop",
        "document_id": "TEST-1",
        "date_raw": "2026-01-01",
        "currency": "YER",
        "total_raw": "100 YER",
        "total_numeric": 100,
    }
    choice = {"message": {"content": json.dumps(document)}, **logprobs}

    def handler(_: httpx.Request) -> httpx.Response:
        # Deliberately construct malformed nonfinite wire values when requested;
        # HTTPX's JSON encoder would reject them before reaching the backend.
        return httpx.Response(200, content=json.dumps({"choices": [choice]}).encode("utf-8"))

    return LlamaServerBackend(transport=httpx.MockTransport(handler))


@pytest.mark.parametrize(
    "logprobs",
    [
        pytest.param({"logprobs": []}, id="metadata-empty-list"),
        pytest.param({"logprobs": False}, id="metadata-boolean"),
        pytest.param({"logprobs": ""}, id="metadata-empty-string"),
        pytest.param({"logprobs": {"content": {}}}, id="content-empty-object"),
        pytest.param({"logprobs": {"content": False}}, id="content-boolean"),
        pytest.param({"logprobs": {"content": ""}}, id="content-empty-string"),
        pytest.param(
            {"logprobs": {"content": [{"logprob": -0.05}, {}]}}, id="partial-missing"
        ),
        pytest.param({"logprobs": {"content": [{}]}}, id="all-missing"),
        pytest.param({"logprobs": {"content": [None]}}, id="token-null"),
        pytest.param({"logprobs": {"content": ["logprob"]}}, id="token-string"),
        pytest.param({"logprobs": {"content": [10]}}, id="token-number"),
        pytest.param({"logprobs": {"content": [{"logprob": None}]}}, id="value-null"),
        pytest.param({"logprobs": {"content": [{"logprob": False}]}}, id="value-false"),
        pytest.param({"logprobs": {"content": [{"logprob": True}]}}, id="value-true"),
        pytest.param({"logprobs": {"content": [{"logprob": "-0.05"}]}}, id="value-string"),
        pytest.param({"logprobs": {"content": [{"logprob": {}}]}}, id="value-object"),
        pytest.param({"logprobs": {"content": [{"logprob": []}]}}, id="value-array"),
        pytest.param({"logprobs": {"content": [{"logprob": float("nan")}]}}, id="value-nan"),
        pytest.param({"logprobs": {"content": [{"logprob": float("inf")}]}}, id="value-inf"),
        pytest.param({"logprobs": {"content": [{"logprob": -float("inf")}]}}, id="value-neg-inf"),
        pytest.param({"logprobs": {"content": [{"logprob": -(10**400)}]}}, id="value-overflow"),
        pytest.param(
            {"logprobs": {"content": [{"logprob": 1.0}, {"logprob": -1.1}]}},
            id="positive-masked-by-negative",
        ),
        pytest.param(
            {"logprobs": {"content": [{"logprob": -0.05}, {"logprob": float("nan")}]}},
            id="partial-nan",
        ),
    ],
)
def test_llama_invalid_token_metadata_cannot_publish_document(
    logprobs: dict[str, object],
) -> None:
    backend = _llama_logprob_backend(logprobs)
    image = _encoded_image()
    response = backend.infer(image, "extract")
    assert response.mean_logprob is not None and math.isnan(response.mean_logprob)
    result = extract(image, backend=backend, preprocess=False)
    assert result.schema_valid is False
    assert result.abstain is True
    assert result.json == {}
    assert result.confidence == 0.0
    assert result.field_confidence == dict.fromkeys(SCALAR_DOC_FIELDS, 0.0)
    assert result.abstained_fields == list(SCALAR_DOC_FIELDS)
    assert math.isfinite(result.latency_ms) and result.latency_ms >= 0.0


@pytest.mark.parametrize(
    ("logprobs", "expected_mean", "expected_confidence"),
    [
        pytest.param({}, None, 0.945, id="missing-metadata"),
        pytest.param({"logprobs": None}, None, 0.945, id="null-metadata"),
        pytest.param({"logprobs": {}}, None, 0.945, id="missing-content"),
        pytest.param({"logprobs": {"content": None}}, None, 0.945, id="null-content"),
        pytest.param({"logprobs": {"content": []}}, None, 0.945, id="empty-content"),
        pytest.param({"logprobs": {"content": [{"logprob": 0}]}}, 0.0, 0.945, id="zero"),
        pytest.param(
            {"logprobs": {"content": [{"logprob": -0.02}, {"logprob": -0.08}]}},
            -0.05,
            0.9209,
            id="unequal-valid",
        ),
        pytest.param(
            {"logprobs": {"content": [{"logprob": -1e308}, {"logprob": -1e308}]}},
            -1e308,
            0.45,
            id="large-finite-negative",
        ),
    ],
)
def test_llama_valid_or_absent_token_metadata_preserves_calibration(
    logprobs: dict[str, object], expected_mean: float | None, expected_confidence: float
) -> None:
    backend = _llama_logprob_backend(logprobs)
    image = _encoded_image()
    response = backend.infer(image, "extract")
    if expected_mean is None:
        assert response.mean_logprob is None
    else:
        assert response.mean_logprob == pytest.approx(expected_mean)
    result = extract(image, backend=backend, preprocess=False)
    assert result.schema_valid is True
    assert result.json["total_numeric"] == 100
    assert result.confidence == expected_confidence
    assert result.abstain is (expected_confidence < 0.55)


def _llama_raw_numeric_backend(token: str, *, content: object = None) -> LlamaServerBackend:
    if content is None:
        content = json.dumps({
            "doc_type": "receipt",
            "vendor_or_org": "Synthetic shop",
            "document_id": "TEST-1",
            "date_raw": "2026-01-01",
            "currency": "YER",
            "total_raw": "100 YER",
            "total_numeric": 100,
        })
    wire = json.dumps({
        "choices": [{
            "message": {"content": content},
            "logprobs": {"content": [{"logprob": "RAW-NUMBER-FIXTURE"}]},
        }]
    }).replace('"RAW-NUMBER-FIXTURE"', token)
    return LlamaServerBackend(transport=httpx.MockTransport(
        lambda _: httpx.Response(200, content=wire.encode("utf-8"))
    ))


@pytest.mark.parametrize(
    "token",
    [
        pytest.param("1e-400", id="positive-underflow"),
        pytest.param("0.0001e-400", id="positive-fraction-underflow"),
        pytest.param("5e-324", id="positive-subnormal"),
        pytest.param("1e400", id="positive-overflow"),
        pytest.param("-1e400", id="negative-overflow"),
    ],
)
def test_llama_exact_wire_invalid_number_rejects_document(token: str) -> None:
    backend = _llama_raw_numeric_backend(token)
    image = _encoded_image()
    response = backend.infer(image, "extract")
    assert response.mean_logprob is not None and math.isnan(response.mean_logprob)
    result = extract(image, backend=backend, preprocess=False)
    assert result.schema_valid is False
    assert result.abstain is True
    assert result.json == {}
    assert result.confidence == 0.0
    assert result.field_confidence == dict.fromkeys(SCALAR_DOC_FIELDS, 0.0)


@pytest.mark.parametrize(
    ("token", "mean"),
    [
        pytest.param("0e-400", 0.0, id="exact-zero"),
        pytest.param("-0.000e-400", 0.0, id="signed-zero"),
        pytest.param("-1e-400", 0.0, id="negative-underflow"),
        pytest.param("-5e-324", -5e-324, id="negative-subnormal"),
        pytest.param("-0.05", -0.05, id="ordinary-negative"),
    ],
)
def test_llama_exact_wire_valid_number_preserves_mean(token: str, mean: float) -> None:
    backend = _llama_raw_numeric_backend(token)
    image = _encoded_image()
    # Exact comparison is intentional: a nonzero subnormal cannot pass as zero.
    assert backend.infer(image, "extract").mean_logprob == mean
    result = extract(image, backend=backend, preprocess=False)
    assert result.schema_valid is True
    assert result.abstain is False
    assert result.confidence == (0.9209 if mean == -0.05 else 0.945)


@pytest.mark.parametrize(
    ("content", "expected"),
    [
        pytest.param(1e-5, "1e-05", id="numeric-scientific"),
        pytest.param(1.0, "1.0", id="numeric-decimal"),
        pytest.param([1e-5], "[1e-05]", id="array"),
        pytest.param({"amount": 1e-5}, "{'amount': 1e-05}", id="object"),
    ],
)
def test_llama_exact_metadata_decode_does_not_change_content_coercion(
    content: object, expected: str,
) -> None:
    backend = _llama_raw_numeric_backend("-0.05", content=content)
    response = backend.infer(_encoded_image(), "extract")
    assert response.raw_text == expected
    assert response.mean_logprob == -0.05


def test_ollama_backend_payload() -> None:
    captured: dict[str, object] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["url"] = str(request.url)
        captured["body"] = json.loads(request.content.decode("utf-8"))
        return httpx.Response(
            200,
            json={"message": {"content": '{"doc_type":"invoice","currency":"AED"}'}},
        )

    backend = OllamaBackend(
        base_url="http://127.0.0.1:11434",
        transport=httpx.MockTransport(handler),
    )
    resp = backend.infer(b"fake-png", "extract please")
    assert captured["url"] == "http://127.0.0.1:11434/api/chat"
    assert resp.backend == "ollama"
    assert '"currency":"AED"' in resp.raw_text


@pytest.mark.parametrize(
    ("fmt", "media_type"), [("PNG", "image/png"), ("JPEG", "image/jpeg"), ("WEBP", "image/webp")]
)
def test_llama_server_image_uri_matches_original_encoding(fmt: str, media_type: str) -> None:
    original = _encoded_image(fmt)

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        uri = body["messages"][1]["content"][1]["image_url"]["url"]
        prefix, encoded = uri.split(",", 1)
        assert prefix == f"data:{media_type};base64"
        assert base64.b64decode(encoded, validate=True) == original
        return httpx.Response(200, json={"choices": []})

    backend = LlamaServerBackend(transport=httpx.MockTransport(handler))
    backend.infer(original, "extract")


@pytest.mark.parametrize("preprocess", [True, False])
def test_extract_llama_server_mime_matches_preprocessing(
    tmp_path: Path, preprocess: bool
) -> None:
    image = _make_sample_image(tmp_path / "receipt.png")

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        prefix, encoded = body["messages"][1]["content"][1]["image_url"]["url"].split(",", 1)
        actual = base64.b64decode(encoded, validate=True)
        with Image.open(io.BytesIO(actual)) as decoded:
            assert decoded.format == ("JPEG" if preprocess else "PNG")
        assert prefix == ("data:image/jpeg;base64" if preprocess else "data:image/png;base64")
        return httpx.Response(200, json={"choices": []})

    backend = LlamaServerBackend(transport=httpx.MockTransport(handler))
    extract(image, backend=backend, preprocess=preprocess)


def test_llama_server_rejects_invalid_image_without_dispatch() -> None:
    def forbidden(_: httpx.Request) -> httpx.Response:
        pytest.fail("Invalid image reached the transport")

    backend = LlamaServerBackend(transport=httpx.MockTransport(forbidden))
    with pytest.raises(ValueError, match="JPEG, PNG, or WebP"):
        backend.infer(b"not-an-image", "extract")


@pytest.mark.parametrize("explicit_transport", [True, False])
@pytest.mark.parametrize(
    ("backend_cls", "base_url", "route", "response"),
    [
        (
            LlamaServerBackend,
            "http://192.168.1.100:8080",
            "/v1/chat/completions",
            {"choices": []},
        ),
        (
            OllamaBackend,
            "http://127.0.0.1:11434",
            "/api/chat",
            {"message": {}},
        ),
    ],
)
def test_explicit_backend_never_trusts_ambient_proxy(
    monkeypatch: pytest.MonkeyPatch,
    backend_cls,
    base_url: str,
    route: str,
    response: dict,
    explicit_transport: bool,
) -> None:
    # No actual proxy or network. Preserve the production choice of default or
    # injected transport and assert ambient configuration is disabled in both.
    monkeypatch.setenv("HTTP_PROXY", "http://127.0.0.1:9")
    monkeypatch.setenv("HTTPS_PROXY", "http://127.0.0.1:9")
    monkeypatch.setenv("ALL_PROXY", "http://127.0.0.1:9")
    monkeypatch.delenv("NO_PROXY", raising=False)
    seen: list[bool] = []
    real_client = httpx.Client

    def handler(request: httpx.Request) -> httpx.Response:
        assert str(request.url) == base_url + route
        return httpx.Response(200, json=response)

    transport = httpx.MockTransport(handler)

    def checked_client(*args, **kwargs):
        assert kwargs["trust_env"] is False
        assert kwargs["transport"] is (transport if explicit_transport else None)
        seen.append(True)
        # Inject the isolated test transport only after checking production arguments.
        kwargs["transport"] = transport
        return real_client(*args, **kwargs)

    monkeypatch.setattr(httpx, "Client", checked_client)
    backend_cls(
        base_url=base_url, transport=transport if explicit_transport else None
    ).infer(_encoded_image(), "extract")
    assert seen == [True]


def test_models_registry_and_cli_commands(tmp_path: Path, capsys) -> None:
    artifacts = list_artifacts("v2.1.1")
    quants = {row["quant"] for row in artifacts}
    assert {"Q4_K_M", "Q8_0", "mmproj-f16", "mobile-lora", "Modelfile"} <= quants

    assert cli_main(["info"]) == 0
    info_out = json.loads(capsys.readouterr().out)
    assert info_out["version"] == "0.5.0"
    assert info_out["license"] == "Apache-2.0"

    assert cli_main(["models", "--version", "v2.0.1"]) == 0
    models_out = capsys.readouterr().out
    assert "aradegdoc-vlm-2b-Q4_K_M.gguf" in models_out
    assert "1225.67" in models_out

    img_path = _make_sample_image(tmp_path / "sample.png")
    assert cli_main(["extract", str(img_path), "--backend", "mock", "--pretty"]) == 0
    extract_out = json.loads(capsys.readouterr().out)
    assert extract_out["schema_valid"] is True
    assert extract_out["abstain"] is False
