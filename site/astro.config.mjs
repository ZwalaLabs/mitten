import { fileURLToPath } from 'node:url';
import { defineConfig } from 'astro/config';
import sitemap from '@astrojs/sitemap';
import { satteri } from '@astrojs/markdown-satteri';
import { repoDocHast, repoDocMdast } from './src/lib/repo-docs.ts';

const repoRoot = fileURLToPath(new URL('..', import.meta.url)).replace(/\/$/, '');

export default defineConfig({
  site: 'https://askmitten.com',
  output: 'static',
  // The early-access pages (src/lib/early.ts EARLY_PAGES) are noindex, so they stay out of the sitemap.
  integrations: [sitemap({ filter: (page) => !/\/(hn|reddit|x|ef)\//.test(page) })],
  build: { inlineStylesheets: 'always' },
  markdown: {
    shikiConfig: { theme: 'rose-pine-dawn' },
    processor: satteri({ mdastPlugins: [repoDocMdast(repoRoot)], hastPlugins: [repoDocHast(repoRoot)] }),
  },
  // astro dev serves pages only; the waitlist API runs in wrangler dev (pnpm dev:api).
  vite: { server: { proxy: { '/api': 'http://127.0.0.1:4326' } } },
});
