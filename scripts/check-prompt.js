// Reads one recorded request (a requests.jsonl line from fake-provider.js) on stdin and counts what its system prompt holds.
// Usage: node scripts/check-prompt.js ASSETS_DIR [skill:NAME | no-skill:NAME | TEXT_THAT_MUST_BE_ABSENT ...]
// skill:NAME wants that card's body once in the system prompt, no-skill:NAME wants it absent; either way it must be absent from every other message.
const fs = require('fs');
const [assets, ...args] = process.argv.slice(2);
const absent = args.filter((a) => !/^(no-)?skill:/.test(a));
const skills = args.filter((a) => /^(no-)?skill:/.test(a));
const count = (hay, needle) => hay.split(needle).length - 1;
const req = JSON.parse(fs.readFileSync(0, 'utf8').trim().split('\n').pop());
const system = req.body.messages
  .filter((m) => m.role === 'system' || m.role === 'developer')
  .map((m) => (typeof m.content === 'string' ? m.content : m.content.map((c) => c.text).join('')))
  .join('\n');
const others = req.body.messages
  .filter((m) => m.role !== 'system' && m.role !== 'developer')
  .map((m) => (typeof m.content === 'string' ? m.content : (m.content || []).map((c) => c.text || '').join('')))
  .join('\n');
const cardBody = (name) => {
  const text = fs.readFileSync(`${assets}/skills/${name}/SKILL.md`, 'utf8');
  return text.slice(text.indexOf('\n---', 3) + 4).trim();
};
// The app swaps AGENTS.md's <!-- act -->A<!-- ask -->B<!-- /act --> wording by the "ask before acting" setting (Skills.brief).
const raw = fs.readFileSync(assets + '/agent/AGENTS.md', 'utf8');
const askFirst = fs.readFileSync(assets + '/agent/ask-first.md', 'utf8').trim();
const ACT = /<!-- act -->\n?([\s\S]*?)(?:<!-- ask -->\n?([\s\S]*?))?<!-- \/act -->/g;
// Lines about spoken answers, <!-- speech -->…<!-- /speech -->, stay only in builds with Features.SPEECH on (Skills.speech).
const SPEECH = /<!-- speech -->([\s\S]*?)<!-- \/speech -->(\n?)/g;
const variant = (ask, speech) =>
  raw.replace(ACT, (_, act, alt) => (ask ? (alt !== undefined ? alt : askFirst) : act)).replace(SPEECH, (_, s, nl) => (speech ? s + nl : '')).trim();
const speaking = count(system, '--say') > 0;
const asking = count(system, variant(true, speaking)) > 0;
const agents = variant(asking, speaking);
const card = fs.readFileSync(assets + '/skills/android-basics/SKILL.md', 'utf8');
const body = card.slice(card.indexOf('\n---', 3) + 4).trim();
let ok = true;
const line = (label, n, want) => {
  const pass = n === want;
  ok = ok && pass;
  console.log(`${pass ? 'ok  ' : 'FAIL'} ${label}: ${n} (want ${want})`);
};
console.log(`request at ${req.at}, system prompt ${system.length} chars`);
line(`AGENTS.md from the APK (${asking ? 'ask before acting' : 'default'}, speech ${speaking ? 'on' : 'off'})`, count(system, agents), 1);
line('android-basics body from the APK', count(system, body), 1);
line('android-basics heading', count(system, '# Skill: android-basics'), 1);
for (const s of skills) {
  const name = s.slice(s.indexOf(':') + 1);
  line(`${name} body in the system prompt`, count(system, cardBody(name)), s.startsWith('no-') ? 0 : 1);
  line(`${name} body in tool output and other messages (${req.body.messages.length - 1} of them)`, count(others, cardBody(name)), 0);
}
for (const a of absent) line(`"${a}"`, count(system, a), 0);
process.exit(ok ? 0 : 1);
