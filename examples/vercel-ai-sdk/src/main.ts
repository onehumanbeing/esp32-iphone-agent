// Ask a model where to tap on a phone screenshot; it answers by calling the Manina tools.
//   MANINA_API_KEY=hsk_live_… AI_GATEWAY_API_KEY=… node src/main.ts screenshot.png "Open Settings"
import { readFile } from 'node:fs/promises';
import { generateText, isStepCount } from 'ai';
import { maninaTools } from './manina.ts';

const [path = 'screenshot.png', task = 'Open Settings'] = process.argv.slice(2);

const result = await generateText({
  // Any AI SDK model works here: a Vercel AI Gateway id, or a provider package such as @ai-sdk/openai.
  model: process.env.MODEL ?? 'openai/gpt-5-mini',
  tools: maninaTools({ screenshot: () => readFile(path) }),
  stopWhen: isStepCount(4),
  system:
    'You help operate a phone from screenshots. Use the act tool for the next step of a task and ' +
    'the locate tool to find one control. Report the action and pixel coordinates you got back.',
  prompt: `Task: ${task}`,
});

for (const step of result.steps) {
  for (const call of step.toolResults) console.log(call.toolName, JSON.stringify(call.output));
}
console.log(result.text);
