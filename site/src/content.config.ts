import { defineCollection } from 'astro:content';
import { glob } from 'astro/loaders';
import { DOCS } from './lib/repo';

// The repo-root docs, read at build time so /open-source has one source: the files on GitHub.
export const collections = {
  repo: defineCollection({
    loader: glob({ pattern: DOCS.map((d) => d.file), base: '..', generateId: ({ entry }) => entry }),
  }),
};
