"""Local Ollama /api/chat backend."""

from __future__ import annotations

import base64
import time
from typing import Any

import httpx

from aradockit.backends.base import BackendResponse
from aradockit.prompts import SYSTEM_PROMPT

DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434"


class OllamaBackend:
    """Sends base64 images and extraction prompts to a local Ollama server."""

    name = "ollama"

    def __init__(
        self,
        base_url: str = DEFAULT_OLLAMA_URL,
        model: str = "aradegdoc-vlm",
        timeout: float = 120.0,
        system_prompt: str = SYSTEM_PROMPT,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.model = model
        self.timeout = timeout
        self.system_prompt = system_prompt
        self._transport = transport

    def _build_payload(self, image_bytes: bytes, prompt: str) -> dict[str, Any]:
        encoded = base64.b64encode(image_bytes).decode("ascii")
        return {
            "model": self.model,
            "stream": False,
            "options": {"temperature": 0.0},
            "messages": [
                {"role": "system", "content": self.system_prompt},
                {"role": "user", "content": prompt, "images": [encoded]},
            ],
        }

    def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
        """POST /api/chat to the configured Ollama instance."""
        url = f"{self.base_url}/api/chat"
        payload = self._build_payload(image_bytes, prompt)
        start = time.perf_counter()
        # Ignore ambient proxy configuration with the default HTTPX transport.
        # A caller-supplied transport remains responsible for its own routing.
        with httpx.Client(
            timeout=self.timeout, transport=self._transport, trust_env=False
        ) as client:
            response = client.post(url, json=payload)
            response.raise_for_status()
            body = response.json()
        latency_ms = (time.perf_counter() - start) * 1000.0

        message = body.get("message") or {}
        content = str(message.get("content", ""))
        return BackendResponse(
            raw_text=content,
            backend=self.name,
            latency_ms=round(latency_ms, 2),
        )
