import json
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer

import httpx
import pytest

from crumb.anthropic_client import AnthropicClient
from crumb.model_client import ToolResults, UserText

TOOL_USE_RESPONSE = {
    "content": [
        {"type": "thinking", "thinking": "Need slots.", "signature": "sig"},
        {"type": "text", "text": "Let me check."},
        {
            "type": "tool_use",
            "id": "toolu_1",
            "name": "check_pickup_slots",
            "input": {"location_id": "lincoln-park", "date": "2026-11-03"},
        },
    ],
    "stop_reason": "tool_use",
}
FINAL_RESPONSE = {"content": [{"type": "text", "text": "See you at 5:15."}], "stop_reason": "end_turn"}
DROP_CONNECTION = 0


@pytest.fixture
def stub_api():
    state = {"requests": [], "responses": []}

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["content-length"])))
            state["requests"].append({"headers": dict(self.headers), "body": body})
            status, payload = state["responses"].pop(0)
            if status == DROP_CONNECTION:
                self.close_connection = True
                return
            data = json.dumps(payload).encode()
            self.send_response(status)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, *args):
            pass

    server = HTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    state["url"] = f"http://127.0.0.1:{server.server_port}"
    yield state
    server.shutdown()


def _client(stub_api):
    return AnthropicClient(api_key="test-key", model="test-model", base_url=stub_api["url"], retry_delay_seconds=0)


def test_tool_use_response_becomes_tool_calls(stub_api):
    stub_api["responses"] = [(200, TOOL_USE_RESPONSE)]
    turn = _client(stub_api).complete("sys", [UserText("Slots?")], [])

    assert turn.stop_reason == "tool_use"
    assert turn.text == "Let me check."
    assert [(c.id, c.name, c.input) for c in turn.tool_calls] == [
        ("toolu_1", "check_pickup_slots", {"location_id": "lincoln-park", "date": "2026-11-03"})
    ]
    assert stub_api["requests"][0]["headers"]["x-api-key"] == "test-key"


def test_follow_up_request_replays_assistant_content_and_leads_with_tool_result(stub_api):
    stub_api["responses"] = [(200, TOOL_USE_RESPONSE), (200, FINAL_RESPONSE)]
    client = _client(stub_api)
    history = [UserText("Slots?")]
    first = client.complete("sys", history, [])
    history += [first, ToolResults({"toolu_1": ({"slots": ["17:15"]}, False)})]

    second = client.complete("sys", history, [])

    sent = stub_api["requests"][1]["body"]["messages"]
    assert sent[1] == {"role": "assistant", "content": TOOL_USE_RESPONSE["content"]}
    assert sent[2]["content"][0]["type"] == "tool_result"
    assert sent[2]["content"][0]["tool_use_id"] == "toolu_1"
    assert second.text == "See you at 5:15."


def test_overloaded_response_is_retried(stub_api):
    stub_api["responses"] = [(529, {"type": "error"}), (200, FINAL_RESPONSE)]
    turn = _client(stub_api).complete("sys", [UserText("Hi")], [])

    assert turn.text == "See you at 5:15."
    assert len(stub_api["requests"]) == 2


def test_bad_request_raises(stub_api):
    stub_api["responses"] = [(400, {"type": "error", "error": {"message": "bad"}})]
    with pytest.raises(httpx.HTTPStatusError):
        _client(stub_api).complete("sys", [UserText("Hi")], [])
    assert len(stub_api["requests"]) == 1


def test_dropped_connection_is_retried(stub_api):
    stub_api["responses"] = [(DROP_CONNECTION, None), (200, FINAL_RESPONSE)]
    turn = _client(stub_api).complete("sys", [UserText("Hi")], [])

    assert turn.text == "See you at 5:15."
    assert len(stub_api["requests"]) == 2


def test_connection_that_keeps_dropping_raises(stub_api):
    stub_api["responses"] = [(DROP_CONNECTION, None)] * 3
    with pytest.raises(httpx.TransportError):
        _client(stub_api).complete("sys", [UserText("Hi")], [])
    assert len(stub_api["requests"]) == 3
