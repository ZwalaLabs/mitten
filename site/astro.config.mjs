import { defineConfig } from 'astro/config';

export default defineConfig({
  site: 'https://askmitten.com',
  output: 'static',
  build: { inlineStylesheets: 'always' },
});
