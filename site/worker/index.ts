import { EARLY_CAP, EARLY_PAGES, LINK_DAYS, type EarlyPage } from '../src/lib/early';
import { GITHUB } from '../src/lib/repo';

type Statement = {
  bind(...values: unknown[]): Statement;
  run(): Promise<{ meta: { changes: number } }>;
  first<T = Record<string, unknown>>(): Promise<T | null>;
};

interface Env {
  ASSETS: { fetch(request: Request): Promise<Response> };
  DB: { prepare(query: string): Statement };
  JOIN_LIMIT: { limit(options: { key: string }): Promise<{ success: boolean }> };
  APK: { get(key: string): Promise<{ body: ReadableStream; size: number; httpEtag: string } | null> };
  APK_KEY: string;
  APK_VERSION: string;
  TURNSTILE_SECRET?: string;
}

const HN_MAX_DOWNLOADS = 10;
// Countries where Play Protect's enhanced fraud protection can block a sideloaded app that uses screen access.
const PLAY_PROTECT_PILOT = new Set(['IN', 'BR', 'SG', 'TH']);

const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;

const json = (body: unknown, status = 200) => Response.json(body, { status, headers: { 'cache-control': 'no-store' } });

const text = (value: unknown, max: number) => {
  if (typeof value !== 'string') return null;
  const trimmed = value.trim().slice(0, max);
  return trimmed || null;
};

async function sha256(value: string) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

// Fails closed: with no secret or no answer from Cloudflare, nobody gets through.
async function human(request: Request, env: Env, token: unknown) {
  if (!env.TURNSTILE_SECRET) {
    console.error('turnstile', 'TURNSTILE_SECRET is not set');
    return false;
  }
  if (typeof token !== 'string' || !token || token.length > 2048) return false;
  const form = new FormData();
  form.append('secret', env.TURNSTILE_SECRET);
  form.append('response', token);
  const ip = request.headers.get('cf-connecting-ip');
  if (ip) form.append('remoteip', ip);
  try {
    const res = await fetch('https://challenges.cloudflare.com/turnstile/v0/siteverify', { method: 'POST', body: form });
    const data = (await res.json()) as { success?: boolean };
    return data.success === true;
  } catch {
    return false;
  }
}

async function readBody(request: Request): Promise<Record<string, unknown> | null> {
  if (Number(request.headers.get('content-length') ?? 0) > 8_000) return null;
  try {
    const body = await request.json();
    return body && typeof body === 'object' ? (body as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

async function details(request: Request, env: Env) {
  const ip = request.headers.get('cf-connecting-ip') ?? 'local';
  if (!(await env.JOIN_LIMIT.limit({ key: `details:${ip}` })).success) return json({ error: 'rate_limited' }, 429);

  const body = await readBody(request);
  const edit = body && text(body.edit, 64);
  if (!body || !edit) return json({ error: 'bad_request' }, 400);

  const result = await env.DB.prepare(
    `UPDATE signups SET link = ?, phone = ?, use_case = ?,
       details_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
     WHERE edit_hash = ? AND details_at IS NULL`,
  )
    .bind(
      profileLink(body.link),
      text(body.phone, 80),
      text(body.use, 400),
      await sha256(edit),
    )
    .run();

  if (result.meta.changes === 0) return json({ error: 'not_found' }, 404);
  return json({ status: 'saved' });
}

function randomToken() {
  const bytes = crypto.getRandomValues(new Uint8Array(24));
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

async function hnLeft(env: Env) {
  const row = await env.DB.prepare('SELECT COUNT(*) AS n FROM hn_grants').first<{ n: number }>();
  return Math.max(0, EARLY_CAP - (row?.n ?? 0));
}

const profileLink = (value: unknown) => {
  const link = text(value, 200);
  if (!link) return null;
  try {
    return /^https?:$/.test(new URL(link).protocol) ? link : null;
  } catch {
    return null;
  }
};

async function hnJoin(request: Request, env: Env) {
  const ip = request.headers.get('cf-connecting-ip') ?? 'local';
  if (!(await env.JOIN_LIMIT.limit({ key: `hn:${ip}` })).success) return json({ error: 'rate_limited' }, 429);

  const body = await readBody(request);
  if (!body) return json({ error: 'bad_request' }, 400);
  if (text(body.company, 200)) return json({ status: 'waitlist', left: 0, edit: crypto.randomUUID() });

  const email = text(body.email, 254)?.toLowerCase();
  if (!email || !EMAIL.test(email)) return json({ error: 'invalid_email' }, 400);
  const use = text(body.use, 400);
  const phone = text(body.phone, 80);
  const link = profileLink(body.link);
  const from: EarlyPage = typeof body.from === 'string' && body.from in EARLY_PAGES ? (body.from as EarlyPage) : 'hn';
  if (!(await human(request, env, body.turnstile))) return json({ error: 'bot_check' }, 403);

  const country = (request as Request & { cf?: { country?: string } }).cf?.country ?? null;
  // An address already on the list keeps its details: knowing an address must not let anyone rewrite them.
  const editToken = crypto.randomUUID();
  const inserted = await env.DB.prepare(
    `INSERT INTO signups (email, edit_hash, country, source, link, phone, use_case, details_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN strftime('%Y-%m-%dT%H:%M:%fZ', 'now') END) ON CONFLICT(email) DO NOTHING`,
  )
    .bind(email, await sha256(editToken), country, from, link, phone, use, use || phone || link ? 1 : 0)
    .run();
  // Only a new signup gets a token for adding details after the fact (POST /api/waitlist/details).
  const edit = inserted.meta.changes > 0 ? editToken : undefined;

  // An address that already has a link never gets a new one: knowing an address must not mint links or kill its owner's.
  const existing = () =>
    env.DB.prepare('SELECT expires_at, downloads FROM hn_grants WHERE email = ?').bind(email).first<{ expires_at: string; downloads: number }>();
  const already = (grant: { expires_at: string; downloads: number }) =>
    json({ status: grant.expires_at > new Date().toISOString() && grant.downloads < HN_MAX_DOWNLOADS ? 'already' : 'used_up' });
  const prior = await existing();
  if (prior) return already(prior);

  const token = randomToken();
  const hash = await sha256(token);
  const expires = new Date(Date.now() + LINK_DAYS * 86_400_000).toISOString();
  // One statement, so D1's single writer makes the count check and the insert atomic: the cap can't be overshot.
  const granted = await env.DB.prepare(
    'INSERT INTO hn_grants (email, token_hash, expires_at, source) SELECT ?, ?, ?, ? WHERE (SELECT COUNT(*) FROM hn_grants) < ? ON CONFLICT(email) DO NOTHING',
  )
    .bind(email, hash, expires, from, EARLY_CAP)
    .run();
  if (granted.meta.changes === 0) {
    const raced = await existing();
    return raced ? already(raced) : json({ status: 'waitlist', left: 0, edit });
  }
  return json({ status: 'granted', url: `/dl/${token}`, days: LINK_DAYS, version: env.APK_VERSION, left: await hnLeft(env), edit }, 201);
}

async function download(request: Request, env: Env, token: string) {
  if (!/^[A-Za-z0-9_-]{20,64}$/.test(token)) return Response.redirect(new URL('/hn/?link=expired', request.url).toString(), 302);
  const now = new Date().toISOString();
  const hash = await sha256(token);
  // Send an expired link back to the page it came from.
  const expired = async () => {
    const grant = await env.DB.prepare('SELECT source FROM hn_grants WHERE token_hash = ?').bind(hash).first<{ source: string }>();
    const page = grant && grant.source in EARLY_PAGES ? grant.source : 'hn';
    return Response.redirect(new URL(`/${page}/?link=expired`, request.url).toString(), 302);
  };
  const valid =
    request.method === 'HEAD'
      ? await env.DB.prepare('SELECT 1 AS ok FROM hn_grants WHERE token_hash = ? AND expires_at > ? AND downloads < ?')
          .bind(hash, now, HN_MAX_DOWNLOADS)
          .first()
      : await env.DB.prepare(
          `UPDATE hn_grants SET downloads = downloads + 1, downloaded_at = coalesce(downloaded_at, ?)
           WHERE token_hash = ? AND expires_at > ? AND downloads < ? RETURNING 1 AS ok`,
        )
          .bind(now, hash, now, HN_MAX_DOWNLOADS)
          .first();
  if (!valid) return expired();

  const apk = await env.APK.get(env.APK_KEY);
  if (!apk) return new Response('the download is missing on our side. email hi@askmitten.com.', { status: 503 });
  return new Response(request.method === 'HEAD' ? null : apk.body, {
    headers: {
      'content-type': 'application/vnd.android.package-archive',
      'content-length': String(apk.size),
      'content-disposition': `attachment; filename="mitten-${env.APK_VERSION}.apk"`,
      'cache-control': 'private, no-store',
      'x-robots-tag': 'noindex',
      etag: apk.httpEtag,
    },
  });
}

const RELEASES = `${GITHUB}/releases`;
const RELEASED_MS = 60_000;
let known: { version: string | null; at: number } | undefined;

// The newest version on GitHub Releases, or null when none is out. Its "latest" address redirects to the release's tag, or to
// the empty list, and unlike GitHub's API has no limit of 60 requests an hour.
async function released() {
  if (known && Date.now() - known.at < RELEASED_MS) return known.version;
  const res = await fetch(`${RELEASES}/latest`, { method: 'HEAD', redirect: 'manual', signal: AbortSignal.timeout(3000) });
  const to = res.headers.get('location');
  const version = to?.match(/\/releases\/tag\/v(\d+\.\d+\.\d+)$/)?.[1] ?? null;
  if (!version && to !== RELEASES) throw new Error(`GitHub answered ${res.status}`);
  known = { version, at: Date.now() };
  return version;
}

// The open download. scripts/release.sh names the file.
async function latest(request: Request) {
  const to = await released().then(
    (v) => (v ? `${RELEASES}/download/v${v}/mitten-${v}.apk` : new URL('/download/', request.url).toString()),
    () => `${RELEASES}/latest`,
  );
  return new Response(null, { status: 302, headers: { location: to, 'cache-control': 'no-store' } });
}

// Once a release is out, the early-access pages and their links would only hand out an older app for an email.
async function early(request: Request, env: Env, pathname: string) {
  const page = pathname.split('/')[1];
  if (await released().catch(() => null)) {
    const to = page === 'dl' ? '/dl/latest' : `/download/?utm_source=${page}`;
    return new Response(null, { status: 302, headers: { location: new URL(to, request.url).toString(), 'cache-control': 'no-store' } });
  }
  return page === 'dl' ? download(request, env, pathname.slice(4)) : env.ASSETS.fetch(request);
}

const POSTHOG_EU = 'https://eu.i.posthog.com';
// Only the ingestion paths posthog-js uses; anything else would make /ev an open proxy.
const POSTHOG_PATHS = /^\/(e|i\/v0\/e|batch|flags|decide)\/?$/;

// Site analytics go through askmitten.com/ev/* because blockers drop requests to PostHog's own host.
// PostHog's cookieless visitor count hashes IP + user agent, so forward the visitor's, not the Worker's.
async function ingest(request: Request, url: URL) {
  const rest = url.pathname.slice('/ev'.length);
  if (!POSTHOG_PATHS.test(rest)) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } });
  const target = new URL(rest + url.search, POSTHOG_EU);
  if (target.origin !== POSTHOG_EU) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } });
  const headers = new Headers(request.headers);
  headers.delete('cookie');
  headers.delete('host');
  const ip = request.headers.get('cf-connecting-ip');
  if (ip) headers.set('x-forwarded-for', ip);
  else headers.delete('x-forwarded-for');
  const reading = request.method === 'GET' || request.method === 'HEAD';
  const res = await fetch(target, { method: request.method, headers, body: reading ? undefined : request.body, redirect: 'manual' });
  const out = new Response(res.body, res);
  out.headers.delete('set-cookie');
  out.headers.set('cache-control', 'no-store');
  out.headers.set('x-content-type-options', 'nosniff');
  return out;
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const { pathname } = url;
    if (pathname === '/email') {
      return new Response(null, { status: 302, headers: { location: 'mailto:hi@askmitten.com' } });
    }
    if (pathname.startsWith('/ev/')) {
      try {
        return await ingest(request, url);
      } catch {
        return new Response(null, { status: 502, headers: { 'cache-control': 'no-store' } });
      }
    }
    if (Object.hasOwn(EARLY_PAGES, pathname.split('/')[1])) return early(request, env, pathname);
    if (!pathname.startsWith('/api/') && !pathname.startsWith('/dl/')) return env.ASSETS.fetch(request);
    const { method } = request;
    const reading = method === 'GET' || method === 'HEAD';

    try {
      if (pathname === '/dl/latest' && reading) return await latest(request);
      if (pathname.startsWith('/dl/') && reading) return await early(request, env, pathname);
      if (pathname === '/api/hn' && reading) {
        const country = (request as Request & { cf?: { country?: string } }).cf?.country;
        const pilot = country ? PLAY_PROTECT_PILOT.has(country) : null;
        return json({ left: await hnLeft(env), cap: EARLY_CAP, version: env.APK_VERSION, pilot });
      }
      if (pathname === '/api/release' && reading) return json({ version: await released() });
      if (pathname === '/api/where' && reading) {
        // Country only, for site analytics: the project discards IPs, so PostHog can't look it up itself.
        const country = (request as Request & { cf?: { country?: string } }).cf?.country;
        return json({ country: country && country !== 'XX' && country !== 'T1' ? country : null });
      }
      if (method !== 'POST') return json({ error: 'method_not_allowed' }, 405);
      if (pathname === '/api/hn') return await hnJoin(request, env);
      if (pathname === '/api/waitlist/details') return await details(request, env);
      return json({ error: 'not_found' }, 404);
    } catch (error) {
      console.error('api', error instanceof Error ? error.message : 'unknown');
      return json({ error: 'server' }, 500);
    }
  },
};
