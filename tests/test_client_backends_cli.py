"""Offline tests for extract(), backends (via MockTransport), and CLI."""

from __future__ import annotations

import base64
import io
import json
from pathlib import Path

import httpx
import pytest
from PIL import Image

from aradockit import extract
from aradockit.backends import LlamaServerBackend, OllamaBackend
from aradockit.cli import main as cli_main
from aradockit.models import list_artifacts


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
