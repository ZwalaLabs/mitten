import { renderSVG } from 'uqr';
import { botCheckMessage, botFailureCode, botToken, spendBotToken, warmBotCheck } from '../lib/turnstile';
import { track } from './track';
import { LINK_DAYS } from '../lib/early';

type Net = { prefix: string; placeholder: string; url: (h: string) => string; host: RegExp; user: (u: URL) => string | undefined };
const nets: Record<string, Net> = {
  hn: { prefix: '', placeholder: 'your HN username', url: (h) => `https://news.ycombinator.com/user?id=${encodeURIComponent(h)}`, host: /(^|\.)news\.ycombinator\.com$/, user: (u) => u.searchParams.get('id') ?? undefined },
  linkedin: { prefix: 'linkedin.com/in/', placeholder: 'username or link', url: (h) => `https://www.linkedin.com/in/${h}`, host: /(^|\.)linkedin\.com$/, user: (u) => u.pathname.match(/^\/in\/([^/?#]+)/)?.[1] },
  x: { prefix: 'x.com/', placeholder: 'username or link', url: (h) => `https://x.com/${h}`, host: /(^|\.)(x|twitter)\.com$/, user: (u) => u.pathname.match(/^\/(?!home|i\/|intent)([A-Za-z0-9_]{1,15})\/?$/)?.[1] },
  reddit: { prefix: 'reddit.com/u/', placeholder: 'username or link', url: (h) => `https://www.reddit.com/user/${h}`, host: /(^|\.)reddit\.com$/, user: (u) => u.pathname.match(/^\/(?:u|user)\/([A-Za-z0-9_-]{3,20})/)?.[1] },
  instagram: { prefix: 'instagram.com/', placeholder: 'username or link', url: (h) => `https://www.instagram.com/${h}`, host: /(^|\.)instagram\.com$/, user: (u) => u.pathname.match(/^\/(?!p\/|reel)([A-Za-z0-9._]{1,30})\/?$/)?.[1] },
};
const copy = {
  missing: 'type your email so we can reach you.',
  invalid: "that doesn’t look like an email. check for a typo?",
  limited: 'too many tries from here. wait a minute, then try again.',
  botCheck: 'we couldn’t check that you’re a person. reload the page and try again, or email hi@askmitten.com.',
  already: ['you already have a link.', `it’s the one shown when you signed up, and it works for ${LINK_DAYS} days from then on any phone. lost it? email hi@askmitten.com from this address, and we’ll send you a new one.`],
  usedUp: ['your link has run out.', 'email hi@askmitten.com from this address, and we’ll send you a new one.'],
  server: "something went wrong on our side. try again in a minute.",
  detailsFailed: 'that didn’t save. try again, or tap skip.',
  detailsEmpty: 'answer any question first, or tap skip.',
};
const asUrl = (value: string) => {
  try {
    const url = new URL(/^https?:\/\//i.test(value) ? value : `https://${value}`);
    return url.hostname.includes('.') && /^(https?:\/\/|www\.)|\//i.test(value) ? url : null;
  } catch {
    return null;
  }
};

const root = document.querySelector<HTMLElement>('[data-hn]')!;
const from = root.dataset.from ?? 'hn';
const cap = root.dataset.cap ?? '';
const form = root.querySelector<HTMLFormElement>('.form')!;
const field = (name: string) => form.elements.namedItem(name) as HTMLInputElement;
const error = form.querySelector<HTMLElement>('.error')!;
const submit = form.querySelector<HTMLButtonElement>('.submit')!;
const label = submit.querySelector<HTMLElement>('[data-label]')!;
const leftEl = document.querySelector<HTMLElement>('[data-left]')!;
const leftLine = document.querySelector<HTMLElement>('[data-left-line]')!;

const card = document.querySelector<HTMLDialogElement>('[data-details]')!;
const install = root.querySelector<HTMLDetailsElement>('[data-install]')!;
const details = card.querySelector<HTMLFormElement>('form')!;
const detail = (name: string) => details.elements.namedItem(name) as HTMLInputElement;
const handle = detail('handle');
const prefix = details.querySelector<HTMLElement>('.prefix')!;
const detailsError = details.querySelector<HTMLElement>('.error')!;
const save = details.querySelector<HTMLButtonElement>('[data-save]')!;
const saveLabel = save.querySelector<HTMLElement>('[data-label]')!;
const net = () => details.querySelector<HTMLInputElement>('input[name="net"]:checked')!.value;

// Every mascot inside a data-face wrapper follows the forms (listening, working, asking, happy).
const faces = document.querySelectorAll<SVGElement>('[data-face] .mitten');
const restMood = faces[0]?.getAttribute('data-mood') ?? 'idle';
const mood = (name: string) => faces.forEach((face) => face.setAttribute('data-mood', name));

let full = false;
const setLeft = (left: number) => {
  leftEl.textContent = String(left);
  leftLine.hidden = left <= 0 || String(left) === cap;
  full = left <= 0;
  if (full) {
    document.querySelector('[data-offer]')!.textContent = `all ${cap} are taken. leave your email and we’ll write when your spot opens.`;
    form.querySelector('[data-form-title]')!.textContent = 'join the waitlist';
    label.textContent = 'join the waitlist';
  }
};
fetch('/api/hn')
  .then((r) => r.json())
  .then((d) => {
    if (typeof d.left === 'number') setLeft(d.left);
    // Shown unless we know the visitor is outside Play Protect's pilot countries.
    if (d.pilot === false) document.querySelector<HTMLElement>('[data-pilot]')!.hidden = true;
  })
  .catch(() => {});
if (new URLSearchParams(location.search).get('link') === 'expired') {
  root.querySelector<HTMLElement>('[data-expired]')!.hidden = false;
  track('hn_link_expired_shown', { page: from });
}

const syncPrefix = () => {
  const n = nets[net()];
  prefix.textContent = n.prefix;
  prefix.hidden = !n.prefix || !!asUrl(handle.value.trim());
  handle.placeholder = n.placeholder;
};
details.querySelectorAll<HTMLInputElement>('input[name="net"]').forEach((radio) => radio.addEventListener('change', syncPrefix));
handle.addEventListener('input', () => {
  const url = asUrl(handle.value.trim());
  const found = url && Object.entries(nets).find(([, n]) => n.host.test(url.hostname));
  if (found) {
    details.querySelector<HTMLInputElement>(`input[name="net"][value="${found[0]}"]`)!.checked = true;
    const user = found[1].user(url);
    if (user) handle.value = decodeURIComponent(user);
  } else if (!url && handle.value.startsWith('@')) {
    handle.value = handle.value.slice(1);
  }
  syncPrefix();
});
syncPrefix();

const profileLink = () => {
  const value = handle.value.trim();
  if (!value) return '';
  return asUrl(value)?.href ?? nets[net()].url(value.replace(/^@/, '').replace(/\s+/g, ''));
};

const fail = (message: string, bad?: HTMLElement) => {
  error.textContent = message;
  if (message) mood('asking');
  form.querySelectorAll('[aria-invalid]').forEach((el) => el.removeAttribute('aria-invalid'));
  if (bad) {
    bad.setAttribute('aria-invalid', 'true');
    bad.focus();
  }
};
form.addEventListener('input', (event) => (event.target as HTMLElement).removeAttribute('aria-invalid'));
const bot = form.querySelector<HTMLElement>('[data-bot]')!;
// Cloudflare's background check takes over 20 s on a slow phone: start it as the page opens. Focus runs it again if the
// token has gone stale since (botToken reuses a fresh token or the check in flight).
warmBotCheck(bot);
field('email').addEventListener('focus', () => warmBotCheck(bot));
const idle = () => !form.hidden && !submit.hasAttribute('data-busy') && !error.textContent;
form.addEventListener('focusin', (event) => (event.target as HTMLElement).matches('input, textarea') && idle() && mood('listening'));
form.addEventListener('focusout', () => idle() && mood(restMood));
form.addEventListener('input', () => !submit.hasAttribute('data-busy') && mood('listening'));
details.addEventListener('input', () => !save.hasAttribute('data-busy') && mood('listening'));

const bubble = document.querySelector<HTMLElement>('[data-bubble]')!;
const say = (line: string) => {
  bubble.textContent = line;
  bubble.getAnimations().forEach((a) => a.cancel());
  bubble.animate?.([{ transform: 'scale(0.9)', opacity: 0 }, { transform: 'none', opacity: 1 }], { duration: matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 400, easing: 'cubic-bezier(.2,1.4,.4,1)' });
};

const show = (panel: string) => {
  form.hidden = true;
  root.querySelector<HTMLElement>('[data-expired]')!.hidden = true;
  const el = root.querySelector<HTMLElement>(panel)!;
  el.hidden = false;
  root.dataset.state = panel.slice(1);
  el.querySelector<HTMLElement>('h2')!.focus();
};

let edit = '';
let asking = false;
let thanks = '';

const finish = (event: 'hn_details_saved' | 'hn_details_skipped') => {
  if (!asking) return;
  asking = false;
  track(event, { page: from });
  if (card.open) card.close();
  mood('happy');
  if (event === 'hn_details_saved') say(thanks);
};
const skipBtn = card.querySelector<HTMLButtonElement>('[data-skip]')!;
skipBtn.addEventListener('click', () => finish('hn_details_skipped'));
// Escape or the phone's back gesture counts as skip, except while a save is on its way.
card.addEventListener('cancel', (event) => save.hasAttribute('data-busy') && event.preventDefault());
card.addEventListener('close', () => finish('hn_details_skipped'));
details.addEventListener('input', () => (detailsError.textContent = ''));

details.addEventListener('submit', async (event) => {
  event.preventDefault();
  if (save.hasAttribute('data-busy')) return;
  const answers = { use: detail('use').value.trim(), phone: detail('phone').value.trim(), link: profileLink() };
  if (!answers.use && !answers.phone && !answers.link) {
    detailsError.textContent = copy.detailsEmpty;
    return;
  }
  detailsError.textContent = '';
  mood('working');
  save.toggleAttribute('data-busy', true);
  skipBtn.disabled = true;
  const before = saveLabel.textContent;
  saveLabel.textContent = 'saving…';
  // The token works once, so a 404 means an earlier try already saved (its reply was just lost or late).
  const saved = await fetch('/api/waitlist/details', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ edit, ...answers }),
    signal: AbortSignal.timeout?.(10000),
  }).then((res) => res.ok || res.status === 404, () => false);
  save.toggleAttribute('data-busy', false);
  skipBtn.disabled = false;
  saveLabel.textContent = before;
  if (saved) return finish('hn_details_saved');
  track('hn_error', { page: from, code: 'details_failed' });
  mood('asking');
  detailsError.textContent = copy.detailsFailed;
});

// Opens over the result, which is already on the page: save or skip, and the link is right there.
const askDetails = (token: unknown, waitlisted: boolean) => {
  if (typeof token !== 'string' || !token || typeof card.showModal !== 'function') return;
  edit = token;
  asking = true;
  thanks = waitlisted ? 'thanks! i’ll email you when your spot opens.' : 'thanks! see you on your phone.';
  card.querySelector('#ask-sub')!.textContent = waitlisted
    ? 'you’re on the list. all optional: answers tell us which tasks and phones to work on next.'
    : 'you’re in, and your download is right behind this. all optional: answers tell us which tasks and phones to work on next.';
  card.showModal();
  card.querySelector<HTMLElement>('h2')!.focus();
  track('hn_details_shown', { page: from });
};
let openedByDownload = false;
install.addEventListener('toggle', () => {
  if (install.open && !openedByDownload) track('hn_install_opened', { page: from });
  openedByDownload = false;
});

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  if (submit.hasAttribute('data-busy')) return;
  const email = field('email').value.trim();
  if (!email) return track('hn_error', { page: from, code: 'missing_email' }), fail(copy.missing, field('email'));
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/.test(email)) return track('hn_error', { page: from, code: 'invalid_email' }), fail(copy.invalid, field('email'));

  fail('');
  mood('working');
  submit.toggleAttribute('data-busy', true);
  const before = label.textContent;
  label.textContent = full ? 'joining…' : 'getting your link…';
  let status = 0;
  let data: Record<string, any> = {};
  const company = field('company').value;
  const error = (code: string) => track('hn_error', { page: from, code });
  if (!company) track('hn_submitted', { page: from, full: String(full) });
  let botFailure = '';
  const turnstile = company ? '' : await botToken(bot).catch((e) => ((botFailure = botFailureCode(e)), ''));
  if (!company && !turnstile) {
    submit.toggleAttribute('data-busy', false);
    label.textContent = before;
    track('hn_error', { page: from, code: 'bot_check', reason: botFailure });
    return fail(botCheckMessage(botFailure));
  }
  try {
    const res = await fetch('/api/hn', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ email, from, company, turnstile }) });
    status = res.status;
    data = await res.json().catch(() => ({}));
  } catch {}
  spendBotToken();
  submit.toggleAttribute('data-busy', false);
  label.textContent = before;

  if (status === 201 && data.status === 'granted') {
    const url = new URL(data.url, location.origin).href;
    const qr = root.querySelector<HTMLElement>('[data-qr]')!;
    qr.innerHTML = renderSVG(url, { border: 1, pixelSize: 6 });
    qr.querySelector('svg')?.setAttribute('aria-label', 'QR code for your download link');
    root.querySelector<HTMLAnchorElement>('[data-download]')!.href = url;
    root.querySelector('[data-version]')!.textContent = data.version ?? '';
    root.querySelector('[data-days]')!.textContent = String(data.days ?? LINK_DAYS);
    const copyBtn = root.querySelector<HTMLButtonElement>('[data-copy]')!;
    root.querySelector('[data-download]')!.addEventListener('click', () => {
      track('hn_download_clicked', { page: from });
      // The browser's download warnings come next, so the steps that answer them open now.
      if (!install.open) {
        openedByDownload = true;
        install.open = true;
      }
    });
    copyBtn.addEventListener('click', async () => {
      track('hn_link_copied', { page: from });
      await navigator.clipboard?.writeText(url).catch(() => {});
      copyBtn.textContent = 'copied';
      setTimeout(() => (copyBtn.textContent = 'copy link'), 1600);
    });
    if (typeof data.left === 'number') setLeft(data.left);
    mood('happy');
    if (!company) track('hn_result', { page: from, result: 'link' });
    say('yay! see you on your phone.');
    show('.granted');
    if (!company) askDetails(data.edit, false);
    return;
  }
  if (status === 200 && data.status === 'waitlist') {
    root.querySelector('[data-email]')!.textContent = email;
    setLeft(0);
    if (!company) track('hn_result', { page: from, result: 'waitlist' });
    mood('happy');
    say(`all ${cap} are gone, but i saved you a spot.`);
    show('.waitlisted');
    if (!company) askDetails(data.edit, true);
    return;
  }
  if (status === 200 && (data.status === 'already' || data.status === 'used_up')) {
    const [title, body] = data.status === 'already' ? copy.already : copy.usedUp;
    root.querySelector('[data-already-title]')!.textContent = title;
    root.querySelector('[data-already-body]')!.textContent = body;
    track('hn_result', { page: from, result: data.status });
    mood(data.status === 'already' ? 'happy' : 'asking');
    say(data.status === 'already' ? 'welcome back!' : 'let’s get you a new one.');
    return show('.already');
  }
  if (status === 400 && data.error === 'invalid_email') return error('invalid_email'), fail(copy.invalid, field('email'));
  if (status === 403 && data.error === 'bot_check') return error('bot_check'), fail(copy.botCheck);
  if (status === 429) return error('rate_limited'), fail(copy.limited);
  error('server');
  fail(copy.server);
});
