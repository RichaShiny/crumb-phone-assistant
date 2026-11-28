"""ModelClient for "Vendor B", a second (mock) LLM provider.

Vendor B's wire format differs from Anthropic's: the system prompt is the first message,
tool calls carry their arguments as a JSON string, tool results are separate "tool" messages,
and stop reasons use different names. The "model" itself is a few keyword rules so the
harness can run offline without an API key.
"""

import json
import re
from typing import Any

from .model_client import AssistantTurn, Message, ToolCall, ToolResults, ToolSpec, UserText

FINISH_REASONS = {"stop": "end_turn", "tool_calls": "tool_use", "length": "max_tokens", "content_filter": "refusal"}


class MockClient:
    def __init__(self):
        self._next_call_id = 0

    def complete(self, system: str, messages: list[Message], tools: list[ToolSpec]) -> AssistantTurn:
        request = {
            "messages": [{"role": "system", "content": system}] + [m for msg in messages for m in _to_vendor_b(msg)],
            "tools": [
                {
                    "type": "function",
                    "function": {"name": t.name, "description": t.description, "parameters": t.input_schema},
                }
                for t in tools
            ],
        }
        choice = self._vendor_b_chat(request)["choices"][0]
        message = choice["message"]
        return AssistantTurn(
            text=message.get("content") or "",
            tool_calls=[
                ToolCall(id=c["id"], name=c["function"]["name"], input=json.loads(c["function"]["arguments"]))
                for c in message.get("tool_calls") or []
            ],
            stop_reason=FINISH_REASONS.get(choice["finish_reason"], choice["finish_reason"]),
            raw=message,
        )

    def _vendor_b_chat(self, request: dict[str, Any]) -> dict[str, Any]:
        system = request["messages"][0]["content"]
        last = request["messages"][-1]

        if last["role"] == "tool":
            slots = json.loads(last["content"]).get("slots") or []
            text = (
                f"You're all set for pickup at {slots[0]}." if slots else "Sorry, there are no pickup slots open then."
            )
            return _reply(text)

        location = re.search(r"location id: ([a-z-]+)", system)
        today = re.search(r"date (\d{4}-\d{2}-\d{2})", system)
        if re.search(r"pick ?up", last["content"], re.IGNORECASE):
            if not (location and today):
                return _reply("Which location and day would you like to pick up from?")
            self._next_call_id += 1
            arguments = {"location_id": location.group(1), "date": today.group(1)}
            return {
                "choices": [
                    {
                        "message": {
                            "role": "assistant",
                            "content": None,
                            "tool_calls": [
                                {
                                    "id": f"call_{self._next_call_id}",
                                    "type": "function",
                                    "function": {"name": "check_pickup_slots", "arguments": json.dumps(arguments)},
                                }
                            ],
                        },
                        "finish_reason": "tool_calls",
                    }
                ]
            }

        return _reply("Thanks for calling Crumb and Co.! How can I help?")


def _reply(text: str) -> dict[str, Any]:
    return {"choices": [{"message": {"role": "assistant", "content": text}, "finish_reason": "stop"}]}


def _to_vendor_b(message: Message) -> list[dict[str, Any]]:
    if isinstance(message, UserText):
        return [{"role": "user", "content": message.text}]
    if isinstance(message, AssistantTurn):
        return [
            {
                "role": "assistant",
                "content": message.text or None,
                "tool_calls": [
                    {"id": c.id, "type": "function", "function": {"name": c.name, "arguments": json.dumps(c.input)}}
                    for c in message.tool_calls
                ]
                or None,
            }
        ]
    if isinstance(message, ToolResults):
        return [
            {"role": "tool", "tool_call_id": call_id, "content": json.dumps(result)}
            for call_id, (result, _is_error) in message.results.items()
        ]
    raise TypeError(f"Unsupported message type: {type(message).__name__}")
