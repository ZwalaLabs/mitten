import { existsSync, statSync } from 'node:fs';
import { basename, dirname, join, posix } from 'node:path';
import { fileURLToPath } from 'node:url';
import GithubSlugger from 'github-slugger';
import type { HastPluginEntry, MdastPluginEntry } from 'satteri';
import { DOCS, blobUrl, rawUrl, treeUrl } from './repo';

type Doc = (typeof DOCS)[number];

// Only the repo-root docs in DOCS get these plugins, so any other Markdown the site adds renders untouched.
function docAt(root: string, fileURL: URL | undefined): Doc | undefined {
  if (!fileURL) return;
  const path = fileURLToPath(fileURL);
  if (dirname(path) !== root) return;
  return DOCS.find((d) => d.file === basename(path));
}

const anchor = (doc: Doc, fragment: string) => (fragment ? `#${doc.id}-${fragment}` : `#${doc.id}`);

// Docs on the page link to each other's sections; any other repo path goes to GitHub, images to raw files.
export function rewriteUrl(root: string, doc: Doc, url: string, kind: 'link' | 'image'): string {
  if (!url || /^[a-z][a-z\d+.-]*:/i.test(url) || url.startsWith('//')) return url;
  const hash = url.indexOf('#');
  const path = hash === -1 ? url : url.slice(0, hash);
  const fragment = hash === -1 ? '' : url.slice(hash + 1);
  if (!path) return fragment ? anchor(doc, fragment) : url;

  const target = posix.normalize(path.startsWith('/') ? path.slice(1) : path).replace(/\/$/, '');
  if (target.startsWith('..')) return url;
  // Files the site itself serves load from askmitten.com, so they work before the repo is public and without GitHub.
  if (kind === 'image' && target.startsWith('site/public/')) return `/${target.slice('site/public/'.length)}`;
  if (kind === 'image') return rawUrl(target);
  const linked = DOCS.find((d) => d.file === target);
  if (linked) return anchor(linked, fragment);
  const full = join(root, target);
  const isDir = existsSync(full) && statSync(full).isDirectory();
  return (isDir ? treeUrl(target) : blobUrl(target)) + (fragment ? `#${fragment}` : '');
}

const rewriteHtml = (root: string, doc: Doc, html: string) =>
  html.replace(/\b(href|src)=(["'])(.*?)\2/gi, (_, attr: string, q: string, url: string) =>
    `${attr}=${q}${rewriteUrl(root, doc, url, attr.toLowerCase() === 'src' ? 'image' : 'link')}${q}`,
  );

export function repoDocMdast(root: string): MdastPluginEntry {
  return (ctx) => {
    const doc = docAt(root, ctx.fileURL);
    if (!doc) return null;
    return {
      name: 'repo-doc-links',
      link(node, c) { c.setField(node, 'url', rewriteUrl(root, doc, node.url, 'link')); },
      definition(node, c) { c.setField(node, 'url', rewriteUrl(root, doc, node.url, 'link')); },
      image(node, c) { c.setField(node, 'url', rewriteUrl(root, doc, node.url, 'image')); },
      html(node, c) { c.setField(node, 'value', rewriteHtml(root, doc, node.value)); },
    };
  };
}

const HEADINGS = ['h1', 'h2', 'h3', 'h4', 'h5', 'h6'];

export function repoDocHast(root: string): HastPluginEntry {
  return (ctx) => {
    const doc = docAt(root, ctx.fileURL);
    if (!doc) return null;
    const slugger = new GithubSlugger();
    return {
      name: 'repo-doc-layout',
      element: [
        {
          // The page gives each doc its own title, so a leading h1 goes and the rest move down a level under it.
          filter: HEADINGS,
          visit(node, c) {
            const id = `${doc.id}-${slugger.slug(c.textContent(node))}`;
            const level = Number(node.tagName[1]);
            if (level === 1 && c.parent(node)?.type === 'root' && c.indexOf(node) === firstElementIndex(c.parent(node))) {
              c.removeNode(node);
              return;
            }
            c.setField(node, 'tagName', `h${Math.min(level + 1, 6)}`);
            c.setProperty(node, 'id', id);
          },
        },
        {
          filter: ['table'],
          visit(node, c) { c.wrapNode(node, { raw: '<div class="table-scroll"></div>' }); },
        },
        {
          filter: ['pre'],
          visit(node, c) {
            const lang = String(node.properties?.dataLanguage ?? '').replace(/[^\w+#.-]/g, '');
            const label = lang && !['plaintext', 'text', 'txt'].includes(lang) ? `<span class="code-lang">${lang}</span>` : '<span></span>';
            c.wrapNode(node, { raw: `<div class="code"><div class="code-bar">${label}<button type="button" class="code-copy" data-copy>copy</button></div></div>` });
          },
        },
      ],
    };
  };
}

function firstElementIndex(parent: { children?: readonly { type: string }[] } | undefined) {
  return parent?.children?.findIndex((n) => n.type === 'element') ?? -1;
}
