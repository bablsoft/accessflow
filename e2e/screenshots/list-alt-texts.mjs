// Prints every website use of a product screenshot with its alt text and caption, grouped by
// image, so they can be compared with the images after a capture run. Exits 1 when a page uses an
// image that is not on disk or has no alt text. Run from anywhere: node e2e/screenshots/list-alt-texts.mjs
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const site = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../website');
const images = path.join(site, 'images/docs');
const clean = (s) => s?.replace(/\s+/g, ' ').trim() ?? '';

const uses = new Map();
const problems = [];
for (const file of readdirSync(site, { recursive: true }).filter((f) => f.endsWith('.html')).sort()) {
  const html = readFileSync(path.join(site, file), 'utf8');
  for (const m of html.matchAll(/<img\b[^>]*?\/images\/docs\/([\w-]+)-dark\.webp"[^>]*>/g)) {
    const name = m[1];
    const alt = clean(/\balt="([^"]*)"/.exec(m[0])?.[1]);
    const rest = html.slice(m.index + m[0].length);
    const figure = rest.slice(0, Math.max(0, rest.indexOf('</figure>')));
    const caption = clean(/<figcaption>([\s\S]*?)<\/figcaption>/.exec(figure)?.[1]);
    if (!alt) problems.push(`${file}: ${name} has no alt text`);
    for (const theme of ['light', 'dark']) {
      if (!existsSync(path.join(images, `${name}-${theme}.webp`))) {
        problems.push(`${file}: ${name}-${theme}.webp is not on disk`);
      }
    }
    if (!uses.has(name)) uses.set(name, []);
    uses.get(name).push({ file, alt, caption });
  }
}

for (const [name, list] of [...uses].sort(([a], [b]) => a.localeCompare(b))) {
  console.log(`\n${name}`);
  for (const { file, alt, caption } of list) {
    console.log(`  ${file}\n    alt:     ${alt}\n    caption: ${caption || '(none)'}`);
  }
}
const captured = readdirSync(images).filter((f) => f.endsWith('-dark.webp')).map((f) => f.slice(0, -10));
const unused = captured.filter((n) => !uses.has(n));
if (unused.length) console.log(`\nOn no page: ${unused.join(', ')}`);
if (problems.length) {
  console.error(`\n${problems.join('\n')}`);
  process.exitCode = 1;
}
