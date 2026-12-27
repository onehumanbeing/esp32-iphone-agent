# OpenAI Agents SDK 的 Manina AI 工具

[English](README.md) | 简体中文

两个封装 [Manina AI](https://manina.ai) 手机操作 API 的 [OpenAI Agents SDK](https://openai.github.io/openai-agents-python/) 工具，让 Agent 能从 iPhone 或 Android 截图里算出该点哪里：

| 工具 | 接口 | 返回 |
| --- | --- | --- |
| `locate(description)` | [`POST /v1/locate`](https://manina.ai/docs/api-locate) | 一个控件的 `point`、`box` 和 `on_screen` |
| `act(goal, plan?, history?)` | [`POST /v1/act`](https://manina.ai/docs/api-act) | 下一步动作（`op`：`TAP`、`TYPE`、`SWIPE_UP`、`OPEN`、`DONE` 等）和像素坐标 |

模型只写描述或目标。截图由你的代码通过 `screenshot()` 提供（返回当前屏幕的 PNG、JPEG 或 WebP 字节），所以工具看的永远是当前屏幕。

每次成功调用 $0.0003（每 1,000 次 $0.30），出错不收费，服务端 100–300 ms 返回。符合条件的新账号送 $0.10 额度。详见 [Models & pricing](https://manina.ai/docs/models)。

## 文件

- `manina_tools.py`：`make_manina_tools(screenshot)` 返回 `[locate, act]` 两个工具；`call_manina()` 是底层 HTTP 调用（只用标准库）。
- `main.py`：最小 Agent，对一张截图跑一个任务。
- `requirements.txt`：`openai-agents`。`requirements-dev.txt` 另加测试用的 pytest。
- `tests/`：离线测试，用本地 mock 服务器，不需要 key 也不联网。

## 运行

```sh
cd examples/openai-agents-sdk
python -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt

export MANINA_API_KEY=hsk_live_...   # https://manina.ai/docs/quickstart
export OPENAI_API_KEY=sk-...
python main.py screenshot.png "Open Settings"
```

接进你自己的 Agent：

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

`MANINA_BASE_URL`（或参数 `base_url=`）可以固定区域：`https://us.llm.manina.ai` 或 `https://sg.llm.manina.ai`。默认 `https://llm.manina.ai` 自动选最近的。

`locate` 只有在 `on_screen` 为 `true` 时才点 `point`。API 出错（`401 key_invalid`、`402 insufficient_balance`、`503 busy` 等）不重试，工具把错误码和信息交回给模型，由它告诉用户怎么处理。见 [Error codes](https://manina.ai/docs/api-errors)。

## 测试

```sh
pip install -r requirements-dev.txt
pytest
```

## 许可证

MIT，属于 [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent)。
