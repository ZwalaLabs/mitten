// PostHog project tokens (phc_…) are public: they can only send events. Paste each project's token here.
const PROD_TOKEN = 'phc_uvmY9fYNTGVbQ8pdcVexKQEqF6fB78UK9JndRxAboCJo';
const DEV_TOKEN = '';
const PROD_HOSTS = ['askmitten.com', 'www.askmitten.com'];
const EU_HOST = 'https://eu.i.posthog.com';

const override = import.meta.env.PUBLIC_POSTHOG_KEY;

// Known at build time, so a build with no token at all ships no PostHog code.
const anyToken = PROD_TOKEN || DEV_TOKEN || override;
export const enabled = !!anyToken;

type Queue = [string, Record<string, string>][];

// Page URLs keep only utm_* in the query and referrers keep none, so a stray ?email=… in a URL is never sent.
const cleanUrl = (value: string, keepUtm: boolean) => {
  try {
    const url = new URL(value);
    const kept = new URLSearchParams();
    if (keepUtm) url.searchParams.forEach((v, k) => k.startsWith('utm_') && kept.append(k, v));
    url.search = kept.toString();
    url.hash = '';
    return url.href;
  } catch {
    return value;
  }
};
const scrub = (props?: Record<string, unknown>) => {
  for (const [key, value] of Object.entries(props ?? {})) {
    if (typeof value === 'string' && /^https?:\/\//i.test(value)) props![key] = cleanUrl(value, !/referrer/i.test(key));
  }
};

export function start() {
  if (anyToken) {
    // Only the live site reports to prod; every other host (astro dev, wrangler dev, previews) uses dev.
    const prod = PROD_HOSTS.includes(location.hostname);
    const token = prod ? PROD_TOKEN : override || DEV_TOKEN;
    if (!token) return;

    // The visitor's country from Cloudflare, added to every event. Started now so it's usually back before PostHog loads.
    const where = prod
      ? fetch('/api/where').then((r) => r.json()).then((d: { country?: string | null }) => d.country ?? null).catch(() => null)
      : Promise.resolve(null);
    let country: string | null = null;
    where.then((c) => (country = c));

    const load = async () => {
      country = await Promise.race([where, new Promise<null>((resolve) => setTimeout(() => resolve(null), 1500))]);
      const { default: posthog } = await import('posthog-js/dist/module.slim');
      posthog.init(token, {
        // Prod goes through the site's own /ev proxy (site/worker/index.ts) so blockers don't drop it.
        api_host: prod ? `${location.origin}/ev` : import.meta.env.PUBLIC_POSTHOG_HOST || EU_HOST,
        ui_host: 'https://eu.posthog.com',
        defaults: '2026-08-30',
        // Stores nothing in the browser; PostHog counts visitors with a daily-salted hash on its servers.
        cookieless_mode: 'always',
        person_profiles: 'never',
        autocapture: false,
        capture_heatmaps: false,
        capture_dead_clicks: false,
        capture_exceptions: false,
        capture_performance: false,
        disable_session_recording: true,
        disable_surveys: true,
        disable_external_dependency_loading: true,
        advanced_disable_flags: true,
        mask_personal_data_properties: true,
        before_send: (event) => {
          if (event) [event.properties, event.$set, event.$set_once].forEach(scrub);
          if (event && country) event.properties.$geoip_country_code = country;
          return event;
        },
      });
      // Waitlist.astro pushes events here before PostHog loads; drain them, then capture directly.
      const pending = ((window as unknown as { mittenTrack?: Queue }).mittenTrack ??= []);
      const capture = ([event, props]: Queue[number]) => posthog.capture(event, props);
      pending.splice(0).forEach(capture);
      pending.push = (...items) => (items.forEach(capture), 0);
    };

    const idle = () => ('requestIdleCallback' in window ? requestIdleCallback(load, { timeout: 3000 }) : setTimeout(load, 200));
    if (document.readyState === 'complete') idle();
    else addEventListener('load', idle, { once: true });
  }
}
