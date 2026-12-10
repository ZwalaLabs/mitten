// Mints one of the early-access links the team hands out by hand. They come out of the same pool of 20 as the pages' links.
// Usage: pnpm invite <email> [--local]
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';

const INVITES = 3;
const CAP = 20; // EARLY_CAP in src/lib/early.ts
const DAYS = 30;
const [email, flag] = process.argv.slice(2);
if (!email || !/^[^\s@'"]+@[^\s@'"]+\.[^\s@'"]{2,}$/.test(email)) {
  console.error('usage: pnpm invite <email> [--local]');
  process.exit(1);
}
const where = flag === '--local' ? '--local' : '--remote';
const token = randomBytes(24).toString('base64url');
const hash = createHash('sha256').update(token).digest('hex');
const expires = new Date(Date.now() + DAYS * 86_400_000).toISOString();
const sql = `INSERT INTO hn_grants (email, token_hash, expires_at, source)
  SELECT '${email.toLowerCase()}', '${hash}', '${expires}', 'invite'
  WHERE (SELECT COUNT(*) FROM hn_grants WHERE source = 'invite') < ${INVITES}
    AND (SELECT COUNT(*) FROM hn_grants) < ${CAP}
  ON CONFLICT(email) DO NOTHING RETURNING 1 AS ok`;
const out = execFileSync('pnpm', ['exec', 'wrangler', 'd1', 'execute', 'DB', where, '--json', '--command', sql], { encoding: 'utf8' });
const made = JSON.parse(out.slice(out.indexOf('[')))[0].results.length;
if (!made) {
  console.error(`no link made: all ${INVITES} invites (or all ${CAP} links) are used, or ${email} already has a link.`);
  process.exit(1);
}
const origin = where === '--local' ? 'http://127.0.0.1:8787' : 'https://askmitten.com';
console.log(`${origin}/dl/${token}\nworks for ${DAYS} days, up to 10 downloads.`);
