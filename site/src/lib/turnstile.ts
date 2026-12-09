type Turnstile = {
  render(el: HTMLElement, options: Record<string, unknown>): string;
  execute(widget: string): void;
  reset(widget: string): void;
};
declare global {
  interface Window { turnstile?: Turnstile }
}

const SITEKEY = import.meta.env.PUBLIC_TURNSTILE_SITEKEY || '0x4AAAAAAGnPGkx0MqAceQZj';
// A token is single-use and lasts 300 s; refresh well before that.
const FRESH_MS = 240_000;
const GIVE_UP_MS = 15_000;

let script: Promise<void> | null = null;
let widget: string | null = null;
let cached: { value: string; at: number } | null = null;
let pending: Promise<string> | null = null;
let waiter: { resolve(token: string): void; reject(error: Error): void } | null = null;

function load() {
  script ??= new Promise<void>((resolve, reject) => {
    const el = document.createElement('script');
    el.src = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
    el.async = true;
    el.onload = () => resolve();
    el.onerror = () => {
      script = null;
      reject(new Error('turnstile_load'));
    };
    document.head.append(el);
  });
  return script;
}

function settle(token: string | null) {
  const w = waiter;
  waiter = null;
  pending = null;
  if (!w) return;
  if (token) w.resolve(token);
  else w.reject(new Error('turnstile'));
}

/** An invisible bot-check token for one signup. Real people never see a challenge. */
export function botToken(): Promise<string> {
  if (cached && Date.now() - cached.at < FRESH_MS) return Promise.resolve(cached.value);
  pending ??= (async () => {
    await load();
    const ts = window.turnstile!;
    return new Promise<string>((resolve, reject) => {
      const mine = { resolve, reject };
      waiter = mine;
      setTimeout(() => waiter === mine && settle(null), GIVE_UP_MS);
      if (!widget) {
        const el = document.createElement('div');
        document.body.append(el);
        widget = ts.render(el, {
          sitekey: SITEKEY,
          execution: 'execute',
          callback: (token: string) => {
            cached = { value: token, at: Date.now() };
            settle(token);
          },
          'error-callback': () => settle(null),
          'expired-callback': () => (cached = null),
        });
      } else {
        ts.reset(widget);
      }
      ts.execute(widget);
    });
  })();
  return pending;
}

/** Start the check early, so the token is ready by the time the form is sent. */
export function warmBotCheck() {
  botToken().catch(() => {});
}

/** Tokens are single-use: drop it once the server has seen it. */
export function spendBotToken() {
  cached = null;
}
