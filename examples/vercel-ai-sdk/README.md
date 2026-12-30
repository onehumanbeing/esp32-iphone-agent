# Manina AI tools for the Vercel AI SDK

English | [简体中文](README.zh-CN.md)

Two [AI SDK](https://ai-sdk.dev) tools that wrap the [Manina AI](https://manina.ai) phone-use API, so a model can work out where to tap on an iPhone or Android screenshot:

| Tool | Endpoint | Returns |
| --- | --- | --- |
| `locate({ description })` | [`POST /v1/locate`](https://manina.ai/docs/api-locate) | `point`, `box` and `on_screen` for one control |
| `act({ goal, plan?, history? })` | [`POST /v1/act`](https://manina.ai/docs/api-act) | The next action (`op`: `TAP`, `TYPE`, `SWIPE_UP`, `OPEN`, `DONE`, …) with pixel coordinates |

The model only writes the description or goal. Your code passes in `screenshot()`, a function that returns the current screen as PNG, JPEG or WebP bytes, so the tools always look at the live screen.

Each answered call costs $0.0003 ($0.30 per 1,000 calls), errors are free, and the server answers in 100–300 ms. Eligible new accounts get $0.10 of credit. See [Models & pricing](https://manina.ai/docs/models).

## Files

- `src/manina.ts`: `maninaTools({ screenshot })` returns `{ locate, act }`; `callManina()` is the plain `fetch` call.
- `src/main.ts`: a minimal `generateText` run on a screenshot file.
- `package.json`: `ai` and `zod`; TypeScript for the type check.
- `test/`: offline tests with a local mock server and the AI SDK's mock model; no key or network needed.

Needs Node.js 22.18 or later (it runs the `.ts` files directly).

## Run

```sh
cd examples/vercel-ai-sdk
npm install

export MANINA_API_KEY=hsk_live_...   # https://manina.ai/docs/quickstart
export AI_GATEWAY_API_KEY=...        # or swap the model for a provider package
node src/main.ts screenshot.png "Open Settings"
```

`MODEL` picks the model (default `openai/gpt-5-mini` through the Vercel AI Gateway). Any AI SDK model works, for example `openai('…')` from `@ai-sdk/openai`.

Use the tools in your own code:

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

`MANINA_BASE_URL` (or `baseUrl`) pins a region: `https://us.llm.manina.ai` or `https://sg.llm.manina.ai`. The default `https://llm.manina.ai` picks the nearest one.

Tap `point` from `locate` only when `on_screen` is `true`. API errors (`401 key_invalid`, `402 insufficient_balance`, `503 busy`, …) are not retried; the tool throws with the code and message, and the AI SDK hands that back to the model so it can tell the user what to do. See [Error codes](https://manina.ai/docs/api-errors).

## Test

```sh
npm run typecheck
npm test
```

## License

MIT, part of [ESP32 iPhone Agent](https://github.com/onehumanbeing/esp32-iphone-agent).
