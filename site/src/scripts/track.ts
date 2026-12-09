export type TrackProps = Record<string, string>;

// Events carry fixed codes only, never anything typed or a full URL.
// They queue on window.mittenTrack until PostHog loads, so nothing on the page waits for analytics.
export function track(event: string, props: TrackProps = {}) {
  if (!document.documentElement.hasAttribute('data-analytics')) return;
  const w = window as unknown as { mittenTrack?: [string, TrackProps][] };
  (w.mittenTrack ??= []).push([event, props]);
}

const HOSTS: [RegExp, string][] = [
  [/(^|\.)github\.com$/, 'github'],
  [/(^|\.)(x|twitter)\.com$/, 'x'],
  [/(^|\.)linkedin\.com$/, 'linkedin'],
  [/(^|\.)instagram\.com$/, 'instagram'],
  [/(^|\.)ycombinator\.com$/, 'hackernews'],
];

// A short name for where a link leads, or null when it stays on askmitten.com.
export function outboundTarget(href: string) {
  try {
    const url = new URL(href, location.href);
    if (url.protocol === 'mailto:') return 'email';
    if (!/^https?:$/.test(url.protocol) || url.hostname === location.hostname) return null;
    return HOSTS.find(([host]) => host.test(url.hostname))?.[1] ?? 'other';
  } catch {
    return null;
  }
}
