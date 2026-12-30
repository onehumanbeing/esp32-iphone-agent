"""Manina AI phone-use API wrapped as two OpenAI Agents SDK tools.

POST /v1/locate (https://manina.ai/docs/api-locate) finds where to tap for one control.
POST /v1/act (https://manina.ai/docs/api-act) returns the next action for a phone task.

The model only writes the description or goal; the screenshot comes from your code
(`screenshot()`), so the tools always look at the current screen.
"""

from __future__ import annotations

import base64
import json
import os
import urllib.error
import urllib.request
from collections.abc import Callable
from typing import Any

from agents import FunctionTool, function_tool

DEFAULT_BASE_URL = "https://llm.manina.ai"  # us.llm.manina.ai / sg.llm.manina.ai pin a region


class ManinaError(RuntimeError):
    """A non-200 answer from the Manina API (never billed)."""

    def __init__(self, status: int, code: str, message: str):
        super().__init__(f"Manina {status} {code}: {message}")
        self.status, self.code = status, code


def call_manina(
    path: str,
    body: dict[str, Any],
    *,
    api_key: str | None = None,
    base_url: str | None = None,
    timeout: float = 30,
) -> dict[str, Any]:
    """POST one request and return the JSON answer, or raise ManinaError.

    Not retried here: 401/402 need the user, and 503 busy says when to retry (Retry-After).
    """
    key = api_key or os.environ.get("MANINA_API_KEY")
    if not key:
        raise ManinaError(401, "unauthorized", "Set MANINA_API_KEY to your Manina API key (hsk_live_...).")
    base = base_url or os.environ.get("MANINA_BASE_URL") or DEFAULT_BASE_URL
    req = urllib.request.Request(
        base + path,
        data=json.dumps(body).encode(),
        headers={"Authorization": f"Bearer {key}", "Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read())
    except urllib.error.HTTPError as e:
        try:
            err = json.loads(e.read()).get("error", {})
        except ValueError:
            err = {}
        raise ManinaError(e.code, err.get("code", "http_error"), err.get("message", e.reason)) from None


def _report_error(_ctx: Any, error: Exception) -> str:
    # Hand the API's code and message to the model so it can tell the user what to do
    # (e.g. 402 insufficient_balance: add credit) instead of a generic failure.
    return f"Manina tool failed: {error}"


def make_manina_tools(
    screenshot: Callable[[], bytes],
    *,
    api_key: str | None = None,
    base_url: str | None = None,
) -> list[FunctionTool]:
    """Return [locate, act] tools that read the current screen from `screenshot()` (PNG/JPEG/WebP bytes)."""

    def image() -> str:
        return base64.b64encode(screenshot()).decode("ascii")

    @function_tool(failure_error_function=_report_error)
    def locate(description: str) -> dict[str, Any]:
        """Find where to tap for one control on the current phone screen.

        Returns point {x, y} and box in screenshot pixels, and on_screen. Only tap point when on_screen is true.

        Args:
            description: One control in plain language, e.g. "Settings app icon" or "the blue Continue button".
        """
        return call_manina("/v1/locate", {"image": image(), "text": description}, api_key=api_key, base_url=base_url)

    @function_tool(failure_error_function=_report_error)
    def act(goal: str, plan: str | None = None, history: str | None = None) -> dict[str, Any]:
        """Get the next action for a phone task on the current screen.

        Returns op (TAP, TYPE, SWIPE_UP, OPEN, BACK, DONE, ...) with pixel coordinates (point, box)
        and payloads such as text or app.

        Args:
            goal: The task, e.g. "Open Wi-Fi settings".
            plan: Numbered steps, one action per line. Omit for a one-shot step.
            history: Last ~5 executed actions, one per line, e.g. {"action": "open", "app": "Settings"} -> screen changed
        """
        body: dict[str, Any] = {"image": image(), "goal": goal}
        if plan:
            body["plan"] = plan
        if history:
            body["history"] = history
        return call_manina("/v1/act", body, api_key=api_key, base_url=base_url)

    return [locate, act]
