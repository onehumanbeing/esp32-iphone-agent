# Vercel AI SDK 的 Manina AI 工具

[English](README.md) | 简体中文

两个封装 [Manina AI](https://manina.ai) 手机操作 API 的 [AI SDK](https://ai-sdk.dev) 工具，让模型能从 iPhone 或 Android 截图里算出该点哪里：

| 工具 | 接口 | 返回 |
| --- | --- | --- |
| `locate({ description })` | [`POST /v1/locate`](https://manina.ai/docs/api-locate) | 一个控件的 `point`、`box` 和 `on_screen` |
| `act({ goal, plan?, history? })` | [`POST /v1/act`](https://manina.ai/docs/api-act) | 下一步动作（`op`：`TAP`、`TYPE`、`SWIPE_UP`、`OPEN`、`DONE` 等）和像素坐标 |

模型只写描述或目标。截图由你的代码通过 `screenshot()` 提供（返回当前屏幕的 PNG、JPEG 或 WebP 字节），所以工具看的永远是当前屏幕。

每次成功调用 $0.0003（每 1,000 次 $0.30），出错不收费，服务端 100–300 ms 返回。符合条件的新账号送 $0.10 额度。详见 [Models & pricing](https://manina.ai/docs/models)。

## 文件

- `src/manina.ts`：`maninaTools({ screenshot })` 返回 `{ locate, act }`；`callManina()` 是底层 `fetch` 调用。
- `src/main.ts`：最小的 `generateText` 示例，对一张截图跑一个任务。
- `package.json`：`ai` 和 `zod`；类型检查用 TypeScript。
- `test/`：离线测试，用本地 mock 服务器和 AI SDK 自带的 mock 模型，不需要 key 也不联网。

需要 Node.js 22.18 及以上（直接运行 `.ts` 文件）。

## 运行

```sh
cd examples/vercel-ai-sdk
npm install

export MANINA_API_KEY=hsk_live_...   # https://manina.ai/docs/quickstart
export AI_GATEWAY_API_KEY=...        # 或者换成某个 provider 包的模型
node src/main.ts screenshot.png "Open Settings"
```

`MODEL` 指定模型（默认通过 Vercel AI Gateway 用 `openai/gpt-5-mini`）。任何 AI SDK 模型都行，比如 `@ai-sdk/openai` 的 `openai('…')`。

在你自己的代码里用：

```ts
import { generateText, isStepCount } from 'ai';
import { maninaTools } from './src/manina.ts';

const { text } = await generateText({
  model: 'openai/gpt-5-mini',
  tools: maninaTools({ screenshot: () => myPhone.screenshotPng() }),
  stopWhen: isStepCount(4),
  prompt: 'Task: Open Wi-Fi settings',
});
```

`MANINA_BASE_URL`（或 `baseUrl`）可以固定区域：`https://us.llm.manina.ai` 或 `https://sg.llm.manina.ai`。默认 `https://llm.manina.ai` 自动选最近的。

`locate` 只有在 `on_screen` 为 `true` 时才点 `point`。API 出错（`401 key_invalid`、`402 insufficient_balance`、`503 busy` 等）不重试，工具带着错误码和信息抛出，AI SDK 会把它交回给模型，由它告诉用户怎么处理。见 [Error codes](https://manina.ai/docs/api-errors)。

## 测试

```sh
npm run typecheck
npm test
```

## 许可证

MIT，属于 [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent)。
