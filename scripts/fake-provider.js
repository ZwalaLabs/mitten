// A stand-in for OpenRouter that runs in Termux: records every request body and answers from a plan, so runs can be checked without a model key.
const fs = require('fs');
const http = require('http');

const dir = process.argv[2];
const port = Number(process.argv[3] || 8799);
const requests = dir + '/requests.jsonl';
const log = (o) => fs.appendFileSync(requests, JSON.stringify({ at: new Date().toISOString(), ...o }) + '\n');

// plan.json is a list of turns; turn N answers the request that already holds N assistant messages.
// A turn is {"text": "..."}, {"bash": "command"} for pi, or {"phone": "command" | ["command", ...]} for the in-app loop.
// A bash turn that is one phone command also serves the in-app loop. "delayMs" holds the reply back; "whole": true sends
// each tool call in one chunk instead of streaming its arguments in pieces; "cost" sets the usage chunk's cost in dollars.
const plan = () => {
  try { return JSON.parse(fs.readFileSync(dir + '/plan.json', 'utf8')); } catch { return [{ text: 'fake answer' }]; }
};

const reply = (body) => {
  const turns = plan();
  const done = (body.messages || []).filter((m) => m.role === 'assistant').length;
  return turns[Math.min(done, turns.length - 1)];
};

// Which tool the request offers decides what a turn becomes: pi offers bash, the in-app loop offers phone.
const calls = (body, turn) => {
  const tools = (body.tools || []).map((t) => t.function && t.function.name);
  if (tools.includes('phone')) {
    const cmds = turn.phone !== undefined ? [].concat(turn.phone) : turn.bash !== undefined ? [turn.bash] : [];
    return cmds.map((command) => ({ name: 'phone', args: JSON.stringify({ command }) }));
  }
  return turn.bash !== undefined ? [{ name: 'bash', args: JSON.stringify({ command: turn.bash }) }] : [];
};

const chunk = (res, model, delta, finish) => res.write('data: ' + JSON.stringify({
  id: 'fake', provider: 'Fake', object: 'chat.completion.chunk', created: Math.floor(Date.now() / 1000), model,
  choices: [{ index: 0, delta, finish_reason: finish || null }],
}) + '\n\n');

http.createServer((req, res) => {
  let raw = '';
  req.on('data', (c) => { raw += c; });
  req.on('end', () => {
    if (req.method === 'GET' || req.method === 'HEAD') {
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(req.method === 'HEAD' ? undefined : JSON.stringify({ data: [] }));
      return;
    }
    let body = {};
    try { body = JSON.parse(raw); } catch {}
    // The X-Mitten-* headers the app sends its own endpoint, so a check can see what the proxy would record.
    const mitten = Object.fromEntries(Object.entries(req.headers).filter(([k]) => k.startsWith('x-mitten-')));
    log({ path: req.url, mitten, body });
    const turn = reply(body);
    const model = body.model || 'fake';
    const tc = calls(body, turn);
    const prompt = JSON.stringify(body.messages || []).length >> 2;
    const usage = { prompt_tokens: prompt, completion_tokens: 1, total_tokens: prompt + 1, prompt_tokens_details: { cached_tokens: 0 }, cost: turn.cost || 0 };
    res.on('close', () => { if (!res.writableEnded) log({ aborted: true, path: req.url }); });
    const send = () => {
      if (res.destroyed) return;
      if (body.stream) {
        res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-cache' });
        res.write(': FAKE PROCESSING\n\n');
        if (tc.length) {
          tc.forEach((c, index) => {
            const id = 'call_' + Date.now() + '_' + index;
            if (turn.whole) {
              chunk(res, model, { role: 'assistant', tool_calls: [{ index, id, type: 'function', function: { name: c.name, arguments: c.args } }] });
              return;
            }
            chunk(res, model, { role: 'assistant', tool_calls: [{ index, id, type: 'function', function: { name: c.name, arguments: '' } }] });
            const cut = Math.ceil(c.args.length / 3);
            for (let i = 0; i < c.args.length; i += cut) chunk(res, model, { tool_calls: [{ index, function: { arguments: c.args.slice(i, i + cut) } }] });
          });
          chunk(res, model, {}, 'tool_calls');
        } else {
          chunk(res, model, { role: 'assistant', content: turn.text });
          chunk(res, model, {}, 'stop');
        }
        res.write('data: ' + JSON.stringify({ id: 'fake', provider: 'Fake', object: 'chat.completion.chunk', model, choices: [], usage }) + '\n\n');
        res.end('data: [DONE]\n\n');
        return;
      }
      const message = tc.length
        ? { role: 'assistant', content: null, tool_calls: tc.map((c, i) => ({ id: 'call_' + Date.now() + '_' + i, type: 'function', function: { name: c.name, arguments: c.args } })) }
        : { role: 'assistant', content: turn.text };
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ id: 'fake', object: 'chat.completion', model, choices: [{ index: 0, message, finish_reason: tc.length ? 'tool_calls' : 'stop' }], usage }));
    };
    if (turn.delayMs) setTimeout(send, turn.delayMs); else send();
  });
}).listen(port, '127.0.0.1');
