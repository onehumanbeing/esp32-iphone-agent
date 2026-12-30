"""Offline tests: a local HTTP server stands in for llm.manina.ai."""

import base64
import json
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer

import pytest
from agents.tool_context import ToolContext

from manina_tools import ManinaError, call_manina, make_manina_tools

PNG = b"\x89PNG-offline"
KEY = "hsk_test_offline"
LOCATE = {
    "id": "loc_2f7c9a1e0b6d4f3a",
    "point": {"x": 1203, "y": 330},
    "box": [1112, 266, 1294, 394],
    "on_screen": True,
    "present_prob": 0.998,
    "confidence": 0.93,
    "guard": None,
    "image": {"width": 1320, "height": 2868},
    "latency_ms": 280,
    "model": "manina-locate-1",
}
ACT = {"id": "act_2f7c9a1e0b6d4f3a", "op": "OPEN", "app": "Settings", "point": None, "model": "manina-act-1"}


@pytest.fixture
def manina():
    seen = []

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            seen.append({"path": self.path, "auth": self.headers["Authorization"], "body": body})
            ok = self.headers["Authorization"] == f"Bearer {KEY}"
            payload = (ACT if self.path == "/v1/act" else LOCATE) if ok else {
                "error": {"code": "key_invalid", "message": "This API key is not valid."}
            }
            data = json.dumps(payload).encode()
            self.send_response(200 if ok else 401)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, *args):
            pass

    server = HTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{server.server_port}", seen
    server.shutdown()


async def invoke(tool, args):
    ctx = ToolContext(context=None, tool_name=tool.name, tool_call_id="call-1", tool_arguments=json.dumps(args))
    return await tool.on_invoke_tool(ctx, json.dumps(args))


def test_tool_schemas():
    locate, act = make_manina_tools(lambda: PNG)
    assert (locate.name, act.name) == ("locate", "act")
    assert locate.params_json_schema["required"] == ["description"]
    assert set(act.params_json_schema["properties"]) == {"goal", "plan", "history"}


async def test_locate_sends_screenshot_and_key(manina):
    base_url, seen = manina
    locate, _ = make_manina_tools(lambda: PNG, api_key=KEY, base_url=base_url)
    out = await invoke(locate, {"description": "Settings app icon"})
    assert out == LOCATE
    assert seen == [
        {
            "path": "/v1/locate",
            "auth": f"Bearer {KEY}",
            "body": {"image": base64.b64encode(PNG).decode(), "text": "Settings app icon"},
        }
    ]


async def test_act_sends_only_set_fields(manina):
    base_url, seen = manina
    _, act = make_manina_tools(lambda: PNG, api_key=KEY, base_url=base_url)
    out = await invoke(act, {"goal": "Open Wi-Fi settings", "plan": "1. Open Settings\n2. Tap Wi-Fi", "history": None})
    assert out == ACT
    assert seen[0]["body"] == {
        "image": base64.b64encode(PNG).decode(),
        "goal": "Open Wi-Fi settings",
        "plan": "1. Open Settings\n2. Tap Wi-Fi",
    }


def test_api_error_raised_once(manina):
    base_url, seen = manina
    with pytest.raises(ManinaError, match="401 key_invalid: This API key is not valid."):
        call_manina("/v1/locate", {"image": "x", "text": "y"}, api_key="hsk_live_wrong", base_url=base_url)
    assert len(seen) == 1


async def test_tool_error_goes_back_to_the_model(manina):
    base_url, _ = manina
    locate, _ = make_manina_tools(lambda: PNG, api_key="hsk_live_wrong", base_url=base_url)
    out = await invoke(locate, {"description": "x"})
    assert "key_invalid" in str(out)


def test_missing_key(monkeypatch):
    monkeypatch.delenv("MANINA_API_KEY", raising=False)
    with pytest.raises(ManinaError, match="Set MANINA_API_KEY"):
        call_manina("/v1/act", {}, base_url="http://127.0.0.1:9")
