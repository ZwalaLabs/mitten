export const REPO = 'ZwalaLabs/mitten';
export const GITHUB = `https://github.com/${REPO}`;
export const LATEST_RELEASE = `${GITHUB}/releases/latest`;

export const blobUrl = (path: string) => `${GITHUB}/blob/main/${path}`;
export const treeUrl = (path: string) => `${GITHUB}/tree/main/${path}`;
export const rawUrl = (path: string) => `https://raw.githubusercontent.com/${REPO}/main/${path}`;

// Rendered on /open-source from the repo root at build time; `id` prefixes each doc's heading ids so they can't collide.
export const DOCS = [
  { file: 'README.md', id: 'readme', title: 'about Mitten.', nav: 'readme' },
  { file: 'SETUP.md', id: 'setup', title: 'set it up.', nav: 'setup' },
  { file: 'CONTRIBUTING.md', id: 'contributing', title: 'help build it.', nav: 'contributing' },
] as const;

export const AGENT_PROMPT = `Clone ${GITHUB} and follow SETUP.md to build Mitten and install it on my Android phone.`;
