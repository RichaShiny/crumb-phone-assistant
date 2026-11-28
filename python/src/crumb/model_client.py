"""Provider-neutral types for talking to an LLM, and the ModelClient interface."""

from dataclasses import dataclass, field
from typing import Any, Protocol


@dataclass
class ToolCall:
    id: str
    name: str
    input: dict[str, Any]


@dataclass
class AssistantTurn:
    text: str
    tool_calls: list[ToolCall]
    # One of: "end_turn", "tool_use", "max_tokens", "refusal", or a provider-specific value.
    stop_reason: str
    # Provider-specific payload for this turn. A provider may use it to replay the turn exactly.
    raw: Any = None


@dataclass
class UserText:
    text: str


@dataclass
class ToolResults:
    # tool_call_id -> (result payload, is_error)
    results: dict[str, tuple[Any, bool]] = field(default_factory=dict)


Message = UserText | AssistantTurn | ToolResults


@dataclass
class ToolSpec:
    name: str
    description: str
    input_schema: dict[str, Any]


class ModelClient(Protocol):
    def complete(self, system: str, messages: list[Message], tools: list[ToolSpec]) -> AssistantTurn: ...
