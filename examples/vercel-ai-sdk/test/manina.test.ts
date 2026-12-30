// Offline: a local HTTP server stands in for llm.manina.ai and a mock model stands in for the LLM.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createServer, type IncomingMessage } from 'node:http';
import type { AddressInfo } from 'node:net';
import { generateText, isStepCount } from 'ai';
import { MockLanguageModelV4 } from 'ai/test';
import { callManina, maninaTools } from '../src/manina.ts';

const PNG = new Uint8Array([0x89, 0x50, 0x4e, 0x47]);
const LOCATE = {
  id: 'loc_2f7c9a1e0b6d4f3a',
  point: { x: 1203, y: 330 },
  box: [1112, 266, 1294, 394],
  on_screen: true,
  present_prob: 0.998,
  confidence: 0.93,
  guard: null,
  image: { width: 1320, height: 2868 },
  latency_ms: 280,
  model: 'manina-locate-1',
};
const ACT = { id: 'act_2f7c9a1e0b6d4f3a', op: 'OPEN', app: 'Settings', point: null, model: 'manina-act-1' };

const seen: { url?: string; auth?: string; body: any }[] = [];
let baseUrl = '';
const server = createServer(async (req: IncomingMessage, res) => {
  let raw = '';
  for await (const chunk of req) raw += chunk;
  const body = JSON.parse(raw);
  seen.push({ url: req.url, auth: req.headers.authorization, body });
  res.setHeader('Content-Type', 'application/json');
  if (req.headers.authorization !== 'Bearer hsk_test_offline') {
    res.statusCode = 401;
    return res.end(JSON.stringify({ error: { code: 'key_invalid', message: 'This API key is not valid.' } }));
  }
  res.end(JSON.stringify(req.url === '/v1/act' ? ACT : LOCATE));
});

before(async () => {
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});
after(() => server.close());

const usage = {
  inputTokens: { total: 1, noCache: 1, cacheRead: undefined, cacheWrite: undefined },
  outputTokens: { total: 1, text: 1, reasoning: undefined },
};

test('a model tool call reaches /v1/locate with the screenshot and the key', async () => {
  seen.length = 0;
  let turn = 0;
  const model = new MockLanguageModelV4({
    doGenerate: async () =>
      turn++ === 0
        ? {
            content: [
              {
                type: 'tool-call',
                toolCallId: 'call-1',
                toolName: 'locate',
                input: JSON.stringify({ description: 'Settings app icon' }),
              },
            ],
            finishReason: { unified: 'tool-calls', raw: undefined },
            usage,
            warnings: [],
          }
        : {
            content: [{ type: 'text', text: 'Tap (1203, 330).' }],
            finishReason: { unified: 'stop', raw: undefined },
            usage,
            warnings: [],
          },
  });

  const result = await generateText({
    model,
    tools: maninaTools({ screenshot: () => PNG, apiKey: 'hsk_test_offline', baseUrl }),
    stopWhen: isStepCount(3),
    prompt: 'Where is Settings?',
  });

  assert.equal(result.text, 'Tap (1203, 330).');
  assert.deepEqual(seen, [
    {
      url: '/v1/locate',
      auth: 'Bearer hsk_test_offline',
      body: { image: Buffer.from(PNG).toString('base64'), text: 'Settings app icon' },
    },
  ]);
  assert.deepEqual(result.steps[0].toolResults[0].output, LOCATE);
});

test('act sends goal and only the optional fields that are set', async () => {
  seen.length = 0;
  const { act } = maninaTools({ screenshot: async () => PNG, apiKey: 'hsk_test_offline', baseUrl });
  const out = await act.execute!(
    { goal: 'Open Wi-Fi settings', plan: '1. Open Settings\n2. Tap Wi-Fi' },
    { toolCallId: 't', messages: [], context: {} },
  );
  assert.deepEqual(out, ACT);
  assert.deepEqual(seen[0].body, {
    image: Buffer.from(PNG).toString('base64'),
    goal: 'Open Wi-Fi settings',
    plan: '1. Open Settings\n2. Tap Wi-Fi',
  });
});

test('API errors are thrown with their code, once', async () => {
  seen.length = 0;
  await assert.rejects(
    callManina('/v1/locate', { image: 'x', text: 'y' }, { apiKey: 'hsk_live_wrong', baseUrl }),
    /Manina \/v1\/locate 401 key_invalid: This API key is not valid\./,
  );
  assert.equal(seen.length, 1);
});

test('a missing key fails before any request', async () => {
  const saved = process.env.MANINA_API_KEY;
  delete process.env.MANINA_API_KEY;
  try {
    await assert.rejects(callManina('/v1/act', {}, { baseUrl }), /Set MANINA_API_KEY/);
  } finally {
    if (saved !== undefined) process.env.MANINA_API_KEY = saved;
  }
});
