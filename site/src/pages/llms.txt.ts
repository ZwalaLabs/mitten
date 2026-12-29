import type { APIRoute } from 'astro';
import { DOCS, GITHUB, rawUrl } from '../lib/repo';

// Fails the build if a page this file links to is renamed or removed.
const pages = import.meta.glob('./{oss,download,privacy,terms}.astro');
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

> Mitten is an open-source Android app: a CRM that lives on your phone, for people who sell on their own. Tell it "set up Amara as a client" and it exports your WhatsApp chat with her and makes her page, with what is pending and what to follow up; you can also share the chat with it yourself. Ask it "what did I promise Amara?" and it answers from her page. It can add calls of up to 10 minutes that your phone's own dialer recorded, for clients only, and tells you each morning what is pending. It also does tasks in your apps when you ask, by reading the screen and tapping and typing the way a person would. It never replies to a client unless you ask it to or set up a rule that does. It runs on Android 14 and up and is a free alpha, with a daily limit, that anyone can download. Its code is under AGPL-3.0-only.

The code lives at ${GITHUB}. To build Mitten, clone the repo and follow SETUP.md: \`scripts/setup.sh\` takes a fresh clone to a debug build on an emulator with no keys.

## Open source

- [Mitten open source](${page('oss')}): the README, setup guide and contributing guide on one page
- [GitHub repo](${GITHUB}): source code, issues and pull requests
- [Download](${page('download')}): the APK of the latest release and how to install it

## Repo docs

${files.map((f) => `- [${f}](${rawUrl(f)}): ${docNotes[f]}`).join('\n')}

## Optional

- [Privacy](${page('privacy')}): what Mitten and askmitten.com collect, and who sees it
- [Terms](${page('terms')}): the terms for using the Mitten alpha
`;

export const GET: APIRoute = () =>
  new Response(body, { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
