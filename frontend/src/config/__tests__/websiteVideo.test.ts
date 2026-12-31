import { existsSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

/**
 * The homepage walkthrough video. Its length is written in four places and its files are only
 * referenced by URL, so a replaced video can leave the page wrong without anything failing.
 */
const here = path.dirname(fileURLToPath(import.meta.url));
const website = path.resolve(here, '../../../../website');
const read = (file: string) => readFileSync(path.join(website, file), 'utf8');

const html = read('index.html');
const appJs = read('app.js');
const captions = read('videos/accessflow-walkthrough.vtt');

const MIB = 1024 * 1024;

const normalize = (text: string) => text.replace(/\s+/g, ' ').trim();

/** Seconds from the `mvhd` box of an MP4. */
const mp4Seconds = (file: string): number => {
  const data = readFileSync(path.join(website, file));
  const at = data.indexOf('mvhd') + 4;
  expect(at, `${file} has no mvhd box`).toBeGreaterThan(4);
  const wide = data[at] === 1;
  const timescale = data.readUInt32BE(at + (wide ? 20 : 12));
  const duration = wide ? Number(data.readBigUInt64BE(at + 24)) : data.readUInt32BE(at + 16);
  return duration / timescale;
};

describe('homepage walkthrough video', () => {
  it('ships every file the page and its structured data reference', () => {
    const urls = [...html.matchAll(/(?:https:\/\/accessflow\.io)?(\/videos\/[^"\s]+)/g)].map((m) => m[1]!);
    expect(new Set(urls).size).toBe(3);
    expect(urls.filter((url) => !existsSync(path.join(website, url)))).toEqual([]);
  });

  it('keeps the file small enough to download before playing', () => {
    // Cloudflare refuses a static asset over 25 MiB; visitors wait for the whole file.
    const size = statSync(path.join(website, 'videos/accessflow-walkthrough.mp4')).size;
    expect(size).toBeLessThan(10 * MIB);
  });

  it('states the real length everywhere', () => {
    const seconds = Math.floor(mp4Seconds('videos/accessflow-walkthrough.mp4'));
    const minutes = Math.floor(seconds / 60);
    const rest = seconds % 60;
    expect(html).toContain(`"duration": "PT${minutes}M${rest}S"`);
    expect(html).toContain(`${minutes} minute ${rest} seconds`);
    expect(appJs).toContain(`Play video (${minutes}:${String(rest).padStart(2, '0')})`);
  });

  it('has a transcript that matches the captions', () => {
    const transcript = html.match(/"transcript": ("(?:[^"\\]|\\.)*")/)?.[1] ?? '""';
    const spoken = JSON.parse(transcript) as string;
    const cues = captions
      .split('\n\n')
      .slice(1)
      .map((cue) => cue.split('\n').slice(1).join(' '))
      .join(' ');
    expect(normalize(spoken)).toBe(normalize(cues));
  });

  it('may play from memory under the content security policy', () => {
    // app.js plays a blob: URL, because the host answers no byte-range requests.
    expect(read('_headers')).toMatch(/Content-Security-Policy:[^\n]*media-src 'self' blob:;/);
    expect(appJs).toContain('URL.createObjectURL(blob)');
  });
});
