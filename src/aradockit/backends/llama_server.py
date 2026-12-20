"""OpenAI-compatible local llama-server backend (zero C++ build required)."""

from __future__ import annotations

import base64
import time
from typing import Any

import httpx

from aradockit.backends.base import BackendResponse
from aradockit.prompts import SYSTEM_PROMPT

DEFAULT_LLAMA_SERVER_URL = "http://127.0.0.1:8080"


class LlamaServerBackend:
    """Sends base64 images and extraction prompts to a local llama-server endpoint."""

    name = "llama-server"

    def __init__(
        self,
        base_url: str = DEFAULT_LLAMA_SERVER_URL,
        model: str = "aradegdoc-vlm",
        timeout: float = 120.0,
        max_tokens: int = 512,
        system_prompt: str = SYSTEM_PROMPT,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.model = model
        self.timeout = timeout
        self.max_tokens = max_tokens
        self.system_prompt = system_prompt
        self._transport = transport

    def _build_payload(self, image_bytes: bytes, prompt: str) -> dict[str, Any]:
        encoded = base64.b64encode(image_bytes).decode("ascii")
        data_uri = f"data:image/png;base64,{encoded}"
        return {
            "model": self.model,
            "temperature": 0.0,
            "max_tokens": self.max_tokens,
            "messages": [
                {"role": "system", "content": self.system_prompt},
                {
                    "role": "user",
                    "content": [
                        {"type": "text", "text": prompt},
                        {"type": "image_url", "image_url": {"url": data_uri}},
                    ],
                },
            ],
        }

    def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
        """POST /v1/chat/completions to the configured llama-server instance."""
        url = f"{self.base_url}/v1/chat/completions"
        payload = self._build_payload(image_bytes, prompt)
        start = time.perf_counter()
        with httpx.Client(timeout=self.timeout, transport=self._transport) as client:
            response = client.post(url, json=payload)
            response.raise_for_status()
            body = response.json()
        latency_ms = (time.perf_counter() - start) * 1000.0

        choices = body.get("choices") or []
        content = ""
        mean_logprob: float | None = None
        if choices:
            message = choices[0].get("message") or {}
            content = str(message.get("content", ""))
            logprobs = (choices[0].get("logprobs") or {}).get("content") or []
            if logprobs:
                vals = [float(item["logprob"]) for item in logprobs if "logprob" in item]
                if vals:
                    mean_logprob = sum(vals) / len(vals)

        return BackendResponse(
            raw_text=content,
            backend=self.name,
            latency_ms=round(latency_ms, 2),
            mean_logprob=mean_logprob,
        )
