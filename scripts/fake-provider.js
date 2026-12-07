// A stand-in for OpenRouter that runs in Termux: records every request body and answers from a plan, so runs can be checked without a model key.
const fs = require('fs');
const http = require('http');

const dir = process.argv[2];
const port = Number(process.argv[3] || 8799);
const requests = dir + '/requests.jsonl';

// plan.json is a list of turns; turn N answers the request that already holds N assistant messages. Each turn is {"text": "..."} or {"bash": "command"}.
const plan = () => {
  try { return JSON.parse(fs.readFileSync(dir + '/plan.json', 'utf8')); } catch { return [{ text: 'fake answer' }]; }
};

const reply = (body) => {
  const turns = plan();
  const done = (body.messages || []).filter((m) => m.role === 'assistant').length;
  return turns[Math.min(done, turns.length - 1)];
};

const chunk = (res, model, delta, finish) => res.write('data: ' + JSON.stringify({
  id: 'fake', object: 'chat.completion.chunk', created: Math.floor(Date.now() / 1000), model,
  choices: [{ index: 0, delta, finish_reason: finish || null }],
}) + '\n\n');

http.createServer((req, res) => {
  let raw = '';
  req.on('data', (c) => { raw += c; });
  req.on('end', () => {
    if (req.method === 'GET') {
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ data: [] }));
      return;
    }
    let body = {};
    try { body = JSON.parse(raw); } catch {}
    fs.appendFileSync(requests, JSON.stringify({ at: new Date().toISOString(), path: req.url, body }) + '\n');
    const turn = reply(body);
    const model = body.model || 'fake';
    const usage = { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 };
    if (body.stream) {
      res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-cache' });
      if (turn.bash) {
        chunk(res, model, { role: 'assistant', tool_calls: [{ index: 0, id: 'call_' + Date.now(), type: 'function', function: { name: 'bash', arguments: JSON.stringify({ command: turn.bash }) } }] });
        chunk(res, model, {}, 'tool_calls');
      } else {
        chunk(res, model, { role: 'assistant', content: turn.text });
        chunk(res, model, {}, 'stop');
      }
      res.write('data: ' + JSON.stringify({ id: 'fake', object: 'chat.completion.chunk', model, choices: [], usage }) + '\n\n');
      res.end('data: [DONE]\n\n');
      return;
    }
    const message = turn.bash
      ? { role: 'assistant', content: null, tool_calls: [{ id: 'call_' + Date.now(), type: 'function', function: { name: 'bash', arguments: JSON.stringify({ command: turn.bash }) } }] }
      : { role: 'assistant', content: turn.text };
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ id: 'fake', object: 'chat.completion', model, choices: [{ index: 0, message, finish_reason: turn.bash ? 'tool_calls' : 'stop' }], usage }));
  });
}).listen(port, '127.0.0.1');
