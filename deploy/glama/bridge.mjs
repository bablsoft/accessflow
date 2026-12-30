// Forwards newline-delimited MCP messages from stdin to AccessFlow's stateless HTTP endpoint.
import { createInterface } from 'node:readline';

const URL = `http://127.0.0.1:${process.env.SERVER_PORT}/mcp`;
const headers = {
  'Content-Type': 'application/json',
  Accept: 'application/json, text/event-stream',
  'X-API-Key': process.env.MCP_API_KEY,
};
const post = (body) => fetch(URL, { method: 'POST', headers, body });
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// The API key exists only once the bootstrap has run, so wait for an accepted call, not for the port.
async function waitUntilReady() {
  const ping = JSON.stringify({ jsonrpc: '2.0', id: 0, method: 'tools/list', params: {} });
  for (let i = 0; i < 600; i++) {
    try {
      process.kill(Number(process.env.APP_PID), 0);
    } catch {
      throw new Error('AccessFlow stopped during startup; see /var/log/accessflow.log');
    }
    try {
      if ((await post(ping)).ok) return;
    } catch {
      // Not listening yet.
    }
    await sleep(500);
  }
  throw new Error('AccessFlow did not become ready in time');
}

async function forward(line) {
  const message = JSON.parse(line);
  const response = await post(line);
  const text = await response.text();
  if (message.id === undefined) return;
  const data = text.startsWith('{') ? text : text.match(/^data:\s*(.*)$/m)?.[1];
  const reply = response.ok && data
    ? JSON.parse(data)
    : { jsonrpc: '2.0', id: message.id, error: { code: -32603, message: `HTTP ${response.status}` } };
  process.stdout.write(`${JSON.stringify(reply)}\n`);
}

const ready = waitUntilReady();
ready.catch((error) => {
  console.error(error.message);
  process.exit(1);
});
const pending = [];
for await (const line of createInterface({ input: process.stdin })) {
  if (line.trim()) pending.push(ready.then(() => forward(line)).catch((e) => console.error(e.message)));
}
await Promise.all(pending);
