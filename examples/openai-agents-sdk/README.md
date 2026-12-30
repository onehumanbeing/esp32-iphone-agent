# Manina AI tools for the OpenAI Agents SDK

English | [简体中文](README.zh-CN.md)

Two [OpenAI Agents SDK](https://openai.github.io/openai-agents-python/) tools that wrap the [Manina AI](https://manina.ai) phone-use API, so an agent can work out where to tap on an iPhone or Android screenshot:

| Tool | Endpoint | Returns |
| --- | --- | --- |
| `locate(description)` | [`POST /v1/locate`](https://manina.ai/docs/api-locate) | `point`, `box` and `on_screen` for one control |
| `act(goal, plan?, history?)` | [`POST /v1/act`](https://manina.ai/docs/api-act) | The next action (`op`: `TAP`, `TYPE`, `SWIPE_UP`, `OPEN`, `DONE`, …) with pixel coordinates |

The model only writes the description or goal. Your code passes in `screenshot()`, a function that returns the current screen as PNG, JPEG or WebP bytes, so the tools always look at the live screen.

Each answered call costs $0.0003 ($0.30 per 1,000 calls), errors are free, and the server answers in 100–300 ms. Eligible new accounts get $0.10 of credit. See [Models & pricing](https://manina.ai/docs/models).

## Files

- `manina_tools.py`: `make_manina_tools(screenshot)` returns the `[locate, act]` tools; `call_manina()` is the plain HTTP call (standard library only).
- `main.py`: a minimal agent that runs one task on a screenshot file.
- `requirements.txt`: `openai-agents`. `requirements-dev.txt` adds pytest for the tests.
- `tests/`: offline tests against a local mock server; no key or network needed.

## Run

```sh
cd examples/openai-agents-sdk
python -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt

export MANINA_API_KEY=hsk_live_...   # https://manina.ai/docs/quickstart
export OPENAI_API_KEY=sk-...
python main.py screenshot.png "Open Settings"
```

Use your own agent:

```python
from agents import Agent, Runner
from manina_tools import make_manina_tools

agent = Agent(
    name="Phone helper",
    instructions="Use act for the next step of a task and locate to find one control.",
    tools=make_manina_tools(screenshot=lambda: my_phone.screenshot_png()),
)
print(Runner.run_sync(agent, "Task: Open Wi-Fi settings").final_output)
```

`MANINA_BASE_URL` (or `base_url=`) pins a region: `https://us.llm.manina.ai` or `https://sg.llm.manina.ai`. The default `https://llm.manina.ai` picks the nearest one.

Tap `point` from `locate` only when `on_screen` is `true`. API errors (`401 key_invalid`, `402 insufficient_balance`, `503 busy`, …) are not retried; the tool hands the code and message back to the model so it can tell the user what to do. See [Error codes](https://manina.ai/docs/api-errors).

## Test

```sh
pip install -r requirements-dev.txt
pytest
```

## License

MIT, part of [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent).
