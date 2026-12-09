type Turnstile = {
  render(el: HTMLElement, options: Record<string, unknown>): string;
  execute(widget: string): void;
  reset(widget: string): void;
  remove(widget: string): void;
};
declare global {
  interface Window { turnstile?: Turnstile }
}

const SITEKEY = import.meta.env.PUBLIC_TURNSTILE_SITEKEY || '0x4AAAAAAGnPGkx0MqAceQZj';
// A token is single-use and lasts 300 s; refresh well before that.
const FRESH_MS = 240_000;
// Only while Cloudflare checks on its own, as a backstop: a slow phone can take well over 15 s. Once it shows its checkbox,
// Turnstile's own timeout-callback ends the wait.
const GIVE_UP_MS = 60_000;

let script: Promise<void> | null = null;
let widget: string | null = null;
let widgetHost: HTMLElement | null = null;
let cached: { value: string; at: number } | null = null;
let pending: Promise<string> | null = null;
let pendingHost: HTMLElement | null = null;
let run = 0;
let waiter: { resolve(token: string): void; reject(error: Error): void; timer: number } | null = null;

function load() {
  script ??= new Promise<void>((resolve, reject) => {
    const el = document.createElement('script');
    el.src = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
    el.async = true;
    el.onload = () => resolve();
    el.onerror = () => {
      script = null;
      el.remove();
      reject(new Error('turnstile_load'));
    };
    document.head.append(el);
  });
  return script;
}

function settle(token: string | null, reason = 'turnstile') {
  if (!token) widgetHost?.removeAttribute('data-interactive');
  const w = waiter;
  waiter = null;
  if (!w) return;
  pending = null;
  clearTimeout(w.timer);
  if (token) w.resolve(token);
  else w.reject(new Error(reason));
}

/**
 * A bot-check token for one signup. Most people never see anything; when Cloudflare isn't sure, its
 * "verify you are human" box appears in `host`, so a real person can click through.
 * Rejects with turnstile_load, turnstile_wait (our backstop), turnstile_timeout (checkbox left), turnstile_unsupported,
 * turnstile_moved or turnstile_<code>.
 */
export function botToken(host: HTMLElement): Promise<string> {
  if (cached && Date.now() - cached.at < FRESH_MS) return Promise.resolve(cached.value);
  if (pending && pendingHost === host) return pending;
  // A check running in another form (the hero, say) would show its checkbox out of sight: start over here.
  if (pending) settle(null, 'turnstile_moved');
  const mine = ++run;
  pendingHost = host;
  const attempt = (async () => {
    try {
      await load();
    } catch (error) {
      if (run === mine) pending = null;
      throw error;
    }
    if (run !== mine) throw new Error('turnstile_moved');
    const ts = window.turnstile;
    if (!ts) {
      pending = null;
      throw new Error('turnstile_load');
    }
    return new Promise<string>((resolve, reject) => {
      const w = { resolve, reject, timer: window.setTimeout(() => waiter === w && settle(null, 'turnstile_wait'), GIVE_UP_MS) };
      waiter = w;
      try {
        if (widget && widgetHost !== host) {
          ts.remove(widget);
          widgetHost?.removeAttribute('data-interactive');
          widget = null;
        }
        if (!widget) {
          widgetHost = host;
          widget = ts.render(host, {
            sitekey: SITEKEY,
            execution: 'execute',
            appearance: 'interaction-only',
            callback: (token: string) => {
              host.removeAttribute('data-interactive');
              cached = { value: token, at: Date.now() };
              settle(token);
            },
            'before-interactive-callback': () => {
              host.setAttribute('data-interactive', '');
              if (waiter) clearTimeout(waiter.timer);
            },
            // The checkbox went unclicked; Turnstile resets without running again, so end the wait here.
            'timeout-callback': () => settle(null, 'turnstile_timeout'),
            'error-callback': (code: string) => {
              settle(null, `turnstile_${code}`);
              return true;
            },
            'unsupported-callback': () => settle(null, 'turnstile_unsupported'),
            'expired-callback': () => (cached = null),
          });
        } else {
          ts.reset(widget);
        }
        ts.execute(widget);
      } catch {
        settle(null, 'turnstile');
      }
    });
  })();
  pending = attempt;
  return attempt;
}

/** Start the check early, so the token is ready (or the checkbox showing) by the time the form is sent. */
export function warmBotCheck(host: HTMLElement) {
  botToken(host).catch(() => {});
}

/** Tokens are single-use: drop it once the server has seen it. */
export function spendBotToken() {
  cached = null;
}

/** A fixed code for analytics: only the shapes botToken produces, never a raw error message. */
export function botFailureCode(error: unknown) {
  const message = error instanceof Error ? error.message : '';
  return /^turnstile_[a-z0-9]{1,24}$/.test(message) ? message : 'turnstile';
}

/** What to tell the person when botToken fails. */
export function botCheckMessage(code: string) {
  if (code === 'turnstile_load')
    return 'Cloudflare’s check that you’re a person didn’t load. try again. if it still doesn’t, your browser is blocking it (Firefox Focus does): open this page in another browser, such as Chrome or Brave.';
  if (code === 'turnstile_timeout' || code === 'turnstile_wait') return 'the check that you’re a person timed out. try again, and tick the box if one appears.';
  return 'we couldn’t check that you’re a person. reload the page and try again, or email hi@askmitten.com.';
}
