// Mints an early-access link by hand, out of the same pool of 20 as the pages' links.
// An address on the waitlist gets a 'waitlist' link and its signup is marked invited; any other address uses one of the
// team's 3 hand-out invites.
// Usage: pnpm invite <email> [--local]
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';

const INVITES = 3;
const CAP = 20; // EARLY_CAP in src/lib/early.ts
const DAYS = 30;
const [raw, flag] = process.argv.slice(2);
if (!raw || !/^[^\s@'"]+@[^\s@'"]+\.[^\s@'"]{2,}$/.test(raw)) {
  console.error('usage: pnpm invite <email> [--local]');
  process.exit(1);
}
const email = raw.toLowerCase();
const where = flag === '--local' ? '--local' : '--remote';
const d1 = (sql) => {
  const out = execFileSync('pnpm', ['exec', 'wrangler', 'd1', 'execute', 'DB', where, '--json', '--command', sql], { encoding: 'utf8' });
  return JSON.parse(out.slice(out.indexOf('[')))[0].results;
};

const waitlist = d1(`SELECT 1 AS ok FROM signups WHERE email = '${email}' AND deleted_at IS NULL`).length > 0;
const token = randomBytes(24).toString('base64url');
const hash = createHash('sha256').update(token).digest('hex');
const expires = new Date(Date.now() + DAYS * 86_400_000).toISOString();
const made = d1(`INSERT INTO hn_grants (email, token_hash, expires_at, source)
  SELECT '${email}', '${hash}', '${expires}', '${waitlist ? 'waitlist' : 'invite'}'
  WHERE (SELECT COUNT(*) FROM hn_grants) < ${CAP}
    ${waitlist ? '' : `AND (SELECT COUNT(*) FROM hn_grants WHERE source = 'invite') < ${INVITES}`}
  ON CONFLICT(email) DO NOTHING RETURNING 1 AS ok`).length;
if (!made) {
  console.error(`no link made: ${email} already has a link, or all ${CAP} links${waitlist ? '' : ` (or all ${INVITES} invites)`} are used.`);
  process.exit(1);
}
if (waitlist) d1(`UPDATE signups SET invited_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now') WHERE email = '${email}'`);
const origin = where === '--local' ? 'http://127.0.0.1:8787' : 'https://askmitten.com';
console.log(`${origin}/dl/${token}\n${waitlist ? 'waitlist invite' : 'invite'}: works for ${DAYS} days, up to 10 downloads.`);
