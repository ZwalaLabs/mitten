import { defineConfig } from 'astro/config';
import sitemap from '@astrojs/sitemap';

export default defineConfig({
  site: 'https://askmitten.com',
  output: 'static',
  // The early-access pages (src/lib/early.ts EARLY_PAGES) are noindex, so they stay out of the sitemap.
  integrations: [sitemap({ filter: (page) => !/\/(hn|reddit|x|ef)\//.test(page) })],
  build: { inlineStylesheets: 'always' },
  // astro dev serves pages only; the waitlist API runs in wrangler dev (pnpm dev:api).
  vite: { server: { proxy: { '/api': 'http://127.0.0.1:4326' } } },
});
