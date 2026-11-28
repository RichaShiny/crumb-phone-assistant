"""ModelClient backed by the Anthropic Messages API."""

import json
import time

import httpx

from .model_client import AssistantTurn, Message, ToolCall, ToolResults, ToolSpec, UserText

RETRYABLE_STATUSES = {429, 500, 502, 503, 529}
MAX_ATTEMPTS = 3


class AnthropicClient:
    def __init__(
        self,
        api_key: str,
        model: str,
        base_url: str = "https://api.anthropic.com",
        max_tokens: int = 1024,
        retry_delay_seconds: float = 2.0,
    ):
        self._http = httpx.Client(
            base_url=base_url,
            headers={"x-api-key": api_key, "anthropic-version": "2023-06-01", "content-type": "application/json"},
            timeout=60.0,
        )
        self._model = model
        self._max_tokens = max_tokens
        self._retry_delay_seconds = retry_delay_seconds

    def complete(self, system: str, messages: list[Message], tools: list[ToolSpec]) -> AssistantTurn:
        body = {
            "model": self._model,
            "max_tokens": self._max_tokens,
            "thinking": {"type": "disabled"},
            "system": system,
            "messages": [_to_wire(m) for m in messages],
            "tools": [{"name": t.name, "description": t.description, "input_schema": t.input_schema} for t in tools],
        }
        response = self._post_with_retries(body)
        content = response["content"]
        return AssistantTurn(
            text=" ".join(block["text"] for block in content if block["type"] == "text"),
            tool_calls=[
                ToolCall(id=block["id"], name=block["name"], input=block["input"])
                for block in content
                if block["type"] == "tool_use"
            ],
            stop_reason=response["stop_reason"],
            raw=content,
        )

    def _post_with_retries(self, body: dict) -> dict:
        for attempt in range(1, MAX_ATTEMPTS + 1):
            try:
                response = self._http.post("/v1/messages", json=body)
            except httpx.TransportError:
                if attempt == MAX_ATTEMPTS:
                    raise
            else:
                if response.status_code not in RETRYABLE_STATUSES or attempt == MAX_ATTEMPTS:
                    break
            time.sleep(self._retry_delay_seconds * attempt)
        if response.is_error:
            raise httpx.HTTPStatusError(
                f"Anthropic API returned {response.status_code}: {response.text}",
                request=response.request,
                response=response,
            )
        return response.json()


def _to_wire(message: Message) -> dict:
    if isinstance(message, UserText):
        return {"role": "user", "content": message.text}
    if isinstance(message, AssistantTurn):
        # Replay the exact content blocks we received; the API requires this for thinking blocks.
        if message.raw is not None:
            return {"role": "assistant", "content": message.raw}
        blocks = [{"type": "text", "text": message.text}] if message.text else []
        blocks += [{"type": "tool_use", "id": c.id, "name": c.name, "input": c.input} for c in message.tool_calls]
        return {"role": "assistant", "content": blocks}
    if isinstance(message, ToolResults):
        return {
            "role": "user",
            "content": [
                {"type": "tool_result", "tool_use_id": call_id, "content": json.dumps(result), "is_error": is_error}
                for call_id, (result, is_error) in message.results.items()
            ],
        }
    raise TypeError(f"Unsupported message type: {type(message).__name__}")
