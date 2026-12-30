// Manina AI phone-use API (https://manina.ai/docs/api-locate, https://manina.ai/docs/api-act)
// wrapped as two AI SDK tools. The model only writes the description or goal; the screenshot
// comes from your code, so the tools always look at the current screen.
import { tool } from 'ai';
import { z } from 'zod';

export type Screenshot = () => Promise<Uint8Array> | Uint8Array;

export interface ManinaOptions {
  /** Returns the current phone screenshot (PNG, JPEG or WebP bytes). */
  screenshot: Screenshot;
  /** Defaults to the MANINA_API_KEY environment variable. */
  apiKey?: string;
  /** Defaults to MANINA_BASE_URL or https://llm.manina.ai (us./sg.llm.manina.ai pin a region). */
  baseUrl?: string;
}

/** POST one request to the Manina API and return its JSON answer, or throw the API's error. */
export async function callManina(
  path: '/v1/locate' | '/v1/act',
  body: Record<string, unknown>,
  { apiKey, baseUrl }: Pick<ManinaOptions, 'apiKey' | 'baseUrl'> = {},
): Promise<Record<string, unknown>> {
  const key = apiKey ?? process.env.MANINA_API_KEY;
  if (!key) throw new Error('Set MANINA_API_KEY to your Manina API key (hsk_live_…).');
  const base = baseUrl ?? process.env.MANINA_BASE_URL ?? 'https://llm.manina.ai';

  const res = await fetch(base + path, {
    method: 'POST',
    headers: { Authorization: `Bearer ${key}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  const data = (await res.json().catch(() => ({}))) as Record<string, any>;
  if (!res.ok) {
    // Not retried here: 401/402 need the user, and 503 busy says when to retry (Retry-After).
    const code = data.error?.code ?? 'http_error';
    throw new Error(`Manina ${path} ${res.status} ${code}: ${data.error?.message ?? res.statusText}`);
  }
  return data;
}

async function screenshotBase64(screenshot: Screenshot): Promise<string> {
  return Buffer.from(await screenshot()).toString('base64');
}

export function maninaTools(options: ManinaOptions) {
  const { screenshot, ...client } = options;
  return {
    locate: tool({
      description:
        'Find where to tap for one control on the current phone screen. Returns point {x, y} and box in ' +
        'screenshot pixels, and on_screen. Only tap point when on_screen is true.',
      inputSchema: z.object({
        description: z
          .string()
          .min(1)
          .max(1000)
          .describe('One control in plain language, e.g. "Settings app icon" or "the blue Continue button"'),
      }),
      execute: async ({ description }) =>
        callManina(
          '/v1/locate',
          { image: await screenshotBase64(screenshot), text: description },
          client,
        ),
    }),
    act: tool({
      description:
        'Get the next action for a phone task on the current screen: op (TAP, TYPE, SWIPE_UP, OPEN, ' +
        'BACK, DONE, …) with pixel coordinates (point, box) and payloads such as text or app.',
      inputSchema: z.object({
        goal: z.string().min(1).max(1000).describe('The task, e.g. "Open Wi-Fi settings"'),
        plan: z
          .string()
          .max(4000)
          .optional()
          .describe('Numbered steps, one action per line. Omit for a one-shot step.'),
        history: z
          .string()
          .max(8000)
          .optional()
          .describe('Last ~5 executed actions, one per line, e.g. {"action": "open", "app": "Settings"} -> screen changed'),
      }),
      execute: async ({ goal, plan, history }) =>
        callManina(
          '/v1/act',
          { image: await screenshotBase64(screenshot), goal, ...(plan && { plan }), ...(history && { history }) },
          client,
        ),
    }),
  };
}
