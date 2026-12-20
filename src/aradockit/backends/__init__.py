"""Inference backends for AraDocKit."""

from aradockit.backends.base import BackendResponse, BaseBackend
from aradockit.backends.llama_server import DEFAULT_LLAMA_SERVER_URL, LlamaServerBackend
from aradockit.backends.mock import MockBackend, MockScenario
from aradockit.backends.ollama import DEFAULT_OLLAMA_URL, OllamaBackend

__all__ = [
    "BackendResponse",
    "BaseBackend",
    "DEFAULT_LLAMA_SERVER_URL",
    "DEFAULT_OLLAMA_URL",
    "LlamaServerBackend",
    "MockBackend",
    "MockScenario",
    "OllamaBackend",
]
