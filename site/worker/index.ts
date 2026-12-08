interface Env {
  ASSETS: { fetch(request: Request): Promise<Response> };
  DB: { prepare(query: string): { bind(...values: unknown[]): { run(): Promise<{ meta: { changes: number } }> } } };
  JOIN_LIMIT: { limit(options: { key: string }): Promise<{ success: boolean }> };
}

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

async function readBody(request: Request): Promise<Record<string, unknown> | null> {
  if (Number(request.headers.get('content-length') ?? 0) > 8_000) return null;
  try {
    const body = await request.json();
    return body && typeof body === 'object' ? (body as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

async function join(request: Request, env: Env) {
  const ip = request.headers.get('cf-connecting-ip') ?? 'local';
  if (!(await env.JOIN_LIMIT.limit({ key: `join:${ip}` })).success) return json({ error: 'rate_limited' }, 429);

  const body = await readBody(request);
  if (!body) return json({ error: 'bad_request' }, 400);
  // Honeypot: real people never see this field.
  if (text(body.company, 200)) return json({ status: 'joined', edit: crypto.randomUUID() }, 201);

  const email = text(body.email, 254)?.toLowerCase();
  if (!email || !EMAIL.test(email)) return json({ error: 'invalid_email' }, 400);

  // TODO(turnstile): verify body.turnstile at https://challenges.cloudflare.com/turnstile/v0/siteverify before inserting.

  const edit = crypto.randomUUID();
  const country = (request as Request & { cf?: { country?: string } }).cf?.country ?? null;
  const result = await env.DB.prepare(
    'INSERT INTO signups (email, edit_hash, country, source) VALUES (?, ?, ?, ?) ON CONFLICT(email) DO NOTHING',
  )
    .bind(email, await sha256(edit), country, text(body.source, 40))
    .run();

  // Telling a repeat signup apart reveals that an address is on the list, which is accepted for a waitlist.
  // No edit token for a repeat: knowing an address must not let anyone write its details.
  if (result.meta.changes === 0) return json({ status: 'exists' });
  return json({ status: 'joined', edit }, 201);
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
      text(body.link, 200),
      text(body.phone, 80),
      text(body.use, 400),
      await sha256(edit),
    )
    .run();

  if (result.meta.changes === 0) return json({ error: 'not_found' }, 404);
  return json({ status: 'saved' });
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const { pathname } = new URL(request.url);
    if (!pathname.startsWith('/api/')) return env.ASSETS.fetch(request);
    if (request.method !== 'POST') return json({ error: 'method_not_allowed' }, 405);

    try {
      if (pathname === '/api/waitlist') return await join(request, env);
      if (pathname === '/api/waitlist/details') return await details(request, env);
      return json({ error: 'not_found' }, 404);
    } catch (error) {
      console.error('waitlist', error instanceof Error ? error.message : 'unknown');
      return json({ error: 'server' }, 500);
    }
  },
};
