"""OpenAI-compatible local llama-server backend (zero C++ build required)."""

from __future__ import annotations

import base64
import io
import math
import time
from decimal import Decimal, InvalidOperation
from typing import Any

import httpx
from PIL import Image

from aradockit.backends.base import BackendResponse
from aradockit.prompts import SYSTEM_PROMPT

DEFAULT_LLAMA_SERVER_URL = "http://127.0.0.1:8080"
_IMAGE_MEDIA_TYPES = {"JPEG": "image/jpeg", "PNG": "image/png", "WEBP": "image/webp"}


def _image_media_type(image_bytes: bytes) -> str:
    """Identify a supported image header, not full pixel or file integrity."""
    try:
        with Image.open(io.BytesIO(image_bytes), formats=tuple(_IMAGE_MEDIA_TYPES)) as image:
            media_type = _IMAGE_MEDIA_TYPES.get(image.format or "")
    except OSError as exc:
        raise ValueError(
            "llama-server requires a recognizable JPEG, PNG, or WebP image header."
        ) from exc
    if media_type is None:
        raise ValueError("llama-server requires a recognizable JPEG, PNG, or WebP image header.")
    return media_type


def _exact_wire_decimal(token: str) -> Decimal:
    """Keep the wire number's sign even if its float representation underflows."""
    try:
        return Decimal(token)
    except InvalidOperation:
        # A syntactically valid exponent can exceed Decimal's representable range.
        # Only logprob admission uses this sentinel; other response fields retain
        # their existing ordinary JSON decoding.
        return Decimal("NaN")


def _mean_token_logprob(choice: dict[str, Any]) -> float | None:
    """Return a finite token mean, optional absence, or an invalid-metadata sentinel.

    Missing/null optional logprobs and empty content preserve the no-prior path.
    A supplied malformed token must never disappear from the denominator or be
    coerced into a valid score. The nonfinite sentinel is intentionally rejected
    by calibrate_extraction, rather than silently treated as optional absence.
    """
    metadata = choice.get("logprobs")
    if metadata is None:
        return None
    if not isinstance(metadata, dict):
        return math.nan
    entries = metadata.get("content")
    if entries is None:
        return None
    if not isinstance(entries, list):
        return math.nan
    if not entries:
        return None

    values: list[float] = []
    for entry in entries:
        if not isinstance(entry, dict) or "logprob" not in entry:
            return math.nan
        value = entry["logprob"]
        # JSON numbers only; bool is an int subclass in Python.
        if isinstance(value, bool) or not isinstance(value, (int, float, Decimal)):
            return math.nan
        if isinstance(value, Decimal) and not value.is_finite():
            return math.nan
        try:
            if value > 0:
                return math.nan
            number = float(value)
        except OverflowError:
            return math.nan
        if not math.isfinite(number):
            return math.nan
        values.append(number)

    try:
        # Scale before summing to avoid overflow for large negative values.
        mean = math.fsum(value / len(values) for value in values)
    except OverflowError:
        return math.nan
    return mean if math.isfinite(mean) and mean <= 0.0 else math.nan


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
        media_type = _image_media_type(image_bytes)
        encoded = base64.b64encode(image_bytes).decode("ascii")
        data_uri = f"data:{media_type};base64,{encoded}"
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
        # Ignore ambient proxy configuration with the default HTTPX transport.
        # A caller-supplied transport remains responsible for its own routing.
        with httpx.Client(
            timeout=self.timeout, transport=self._transport, trust_env=False
        ) as client:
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
            # Preserve the existing content and envelope decoding above. Only
            # the supplied token metadata needs exact decimal wire numbers, so
            # a tiny positive value cannot disappear into float zero.
            if choices[0].get("logprobs") is not None:
                exact_body = response.json(parse_float=_exact_wire_decimal)
                mean_logprob = _mean_token_logprob(exact_body["choices"][0])

        return BackendResponse(
            raw_text=content,
            backend=self.name,
            latency_ms=round(latency_ms, 2),
            mean_logprob=mean_logprob,
        )
