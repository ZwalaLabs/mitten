import type { APIRoute } from 'astro';
import { DOCS, GITHUB, rawUrl } from '../lib/repo';

// Fails the build if a page this file links to is renamed or removed.
const pages = import.meta.glob('./{open-source,download,privacy,terms}.astro');
const page = (name: string) => {
  if (!pages[`./${name}.astro`]) throw new Error(`llms.txt links to /${name}, but src/pages/${name}.astro is missing.`);
  return `https://askmitten.com/${name}/`;
};

const docNotes: Record<string, string> = {
  'README.md': 'what Mitten is and what is in the repo',
  'SETUP.md': 'one script that takes a fresh clone to a debug build on an emulator; start here if you are a coding agent',
  'CONTRIBUTING.md': 'how to propose and test a change',
  'AGENTS.md': 'how Mitten is built and the rules for anyone, human or agent, changing the code',
};

const files = [...DOCS.map((d) => d.file), 'AGENTS.md'];

const body = `# Mitten

> Mitten is an open-source Android app that does the boring work on your phone. You say what you need, and it works through your apps for you by reading the screen and tapping and typing the way a person would. It runs on Android 14 and up and is in a closed alpha, so the APK is invite-only for now. Its code is under AGPL-3.0-only.

The code lives at ${GITHUB}. To build Mitten, clone the repo and follow SETUP.md: \`scripts/setup.sh\` takes a fresh clone to a debug build on an emulator with no keys.

## Open source

- [Mitten open source](${page('open-source')}): the README, setup guide and contributing guide on one page
- [GitHub repo](${GITHUB}): source code, issues and pull requests
- [Join the alpha](${page('download')}): the app is in a closed alpha, so ask for an invite here to get the APK

## Repo docs

${files.map((f) => `- [${f}](${rawUrl(f)}): ${docNotes[f]}`).join('\n')}

## Optional

- [Privacy](${page('privacy')}): what Mitten and askmitten.com collect, and who sees it
- [Terms](${page('terms')}): the terms for using the Mitten alpha
`;

export const GET: APIRoute = () =>
  new Response(body, { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
