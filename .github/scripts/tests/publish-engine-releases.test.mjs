// Offline tests for publish-engine-releases.mjs and the engine URL rule: a fake `gh` on PATH keeps
// its releases in a JSON file and logs every call.
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { afterEach, beforeEach, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { engineReleaseProblem } from '../engine-release-url.mjs';

const SCRIPT = fileURLToPath(new URL('../publish-engine-releases.mjs', import.meta.url));
const JAR = 'accessflow-engine-redis-1.0.6-all.jar';
const TAG = 'engine-redis-1.0.6';
const URL_OK = `https://github.com/bablsoft/accessflow/releases/download/${TAG}/${JAR}`;
const sha = (s) => createHash('sha256').update(s).digest('hex');

const FAKE_GH = `#!${process.execPath}
const { createHash } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const [, verb, tag, ...rest] = process.argv.slice(2);
fs.appendFileSync('calls.log', process.argv.slice(2).join(' ').replaceAll('\\n', ' ') + '\\n');
if (process.env.GH_DOWN) { console.error('HTTP 503'); process.exit(1); }
const db = JSON.parse(fs.readFileSync('releases.json', 'utf8'));
if (verb === 'view') {
  if (!db[tag]) { console.error('release not found'); process.exit(1); }
  console.log(JSON.stringify(db[tag]));
} else {
  if (verb === 'delete') delete db[tag];
  if (verb === 'create') {
    const digest = 'sha256:' + createHash('sha256').update(fs.readFileSync(rest[0])).digest('hex');
    db[tag] = { isDraft: false, assets: [{ name: path.basename(rest[0]), digest }] };
  }
  fs.writeFileSync('releases.json', JSON.stringify(db));
}
`;

let dir;

function manifest(id, driver) {
  mkdirSync(path.join(dir, 'connectors', id), { recursive: true });
  writeFileSync(path.join(dir, 'connectors', id, 'connector.json'), JSON.stringify({
    id, driver: { type: 'url', url: URL_OK, fileName: JAR, sha256: sha('jar'), ...driver },
  }));
}

function setReleases(releases) {
  writeFileSync(path.join(dir, 'releases.json'), JSON.stringify(releases));
}

function run(args = [], env = {}) {
  const r = spawnSync(process.execPath, [SCRIPT, '--jars', 'jars', ...args], {
    cwd: dir,
    encoding: 'utf8',
    env: { ...process.env, PATH: `${dir}/bin:${process.env.PATH}`, ...env },
  });
  const log = path.join(dir, 'calls.log');
  const calls = existsSync(log) ? readFileSync(log, 'utf8') : '';
  return { ...r, calls, releases: JSON.parse(readFileSync(path.join(dir, 'releases.json'), 'utf8')) };
}

beforeEach(() => {
  dir = mkdtempSync(path.join(tmpdir(), 'engine-releases-'));
  mkdirSync(path.join(dir, 'bin'));
  mkdirSync(path.join(dir, 'jars'));
  writeFileSync(path.join(dir, 'bin', 'gh'), FAKE_GH);
  chmodSync(path.join(dir, 'bin', 'gh'), 0o755);
  writeFileSync(path.join(dir, 'jars', JAR), 'jar');
  setReleases({});
  manifest('redis');
});

afterEach(() => rmSync(dir, { recursive: true, force: true }));

test('publishes a new version and never marks it Latest', () => {
  const r = run(['--target', 'abc123']);
  assert.equal(r.status, 0, r.stderr);
  assert.equal(r.releases[TAG].assets[0].digest, `sha256:${sha('jar')}`);
  const create = r.calls.split('\n').find((c) => c.startsWith('release create'));
  assert.match(create, /--latest=false/);
  assert.match(create, /--target abc123/);
  assert.match(create, /--repo bablsoft\/accessflow/);
});

test('skips a version that is already published with the same bytes', () => {
  setReleases({ [TAG]: { isDraft: false, assets: [{ name: JAR, digest: `sha256:${sha('jar')}` }] } });
  const r = run();
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /already published, skipped/);
  assert.doesNotMatch(r.calls, /release (create|delete)/);
});

for (const [name, assets, message] of [
  ['different bytes', [{ name: JAR, digest: `sha256:${sha('other')}` }], /bump the plugin version/],
  ['no digest', [{ name: JAR }], /no digest/],
  ['no jar', [], /published without/],
]) {
  test(`fails, and changes nothing, when the published version has ${name}`, () => {
    setReleases({ [TAG]: { isDraft: false, assets } });
    const r = run();
    assert.equal(r.status, 1);
    assert.match(r.stderr, message);
    assert.doesNotMatch(r.calls, /release (create|delete)/);
  });
}

test('replaces the draft a failed run left behind', () => {
  setReleases({ [TAG]: { isDraft: true, assets: [] } });
  const r = run();
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.calls, /release delete engine-redis-1\.0\.6[\s\S]*release create/);
  assert.equal(r.releases[TAG].isDraft, false);
});

test('dry run creates and deletes nothing', () => {
  setReleases({ [TAG]: { isDraft: true, assets: [] } });
  const r = run(['--dry-run']);
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /would replace the leftover draft and publish/);
  assert.doesNotMatch(r.calls, /release (create|delete)/);
});

test('a failed lookup is an error, not "not published yet"', () => {
  const r = run([], { GH_DOWN: '1' });
  assert.equal(r.status, 1);
  assert.match(r.stderr, /could not look up release/);
  assert.doesNotMatch(r.calls, /release create/);
});

test('checks every jar before it publishes the first one', () => {
  writeFileSync(path.join(dir, 'jars', 'accessflow-engine-zzz-1.0.0-all.jar'), 'x');
  const r = run();
  assert.equal(r.status, 1);
  assert.match(r.stderr, /no connector manifest names this jar/);
  assert.equal(r.calls, '');
});

test('refuses a jar that does not match its pin, in any manifest that shares it', () => {
  manifest('valkey', { sha256: sha('stale') });
  const r = run();
  assert.equal(r.status, 1);
  assert.match(r.stderr, /\[valkey\].*the manifest pins/);
  assert.equal(r.calls, '');
});

test('fails when there is nothing to publish', () => {
  rmSync(path.join(dir, 'jars', JAR));
  assert.equal(run().status, 1);
});

test('the engine URL must be the release asset of exactly that file', () => {
  assert.equal(engineReleaseProblem({ url: URL_OK, fileName: JAR }), null);
  for (const url of [
    `https://bablsoft.github.io/accessflow/engines/${JAR}`,
    URL_OK.replace('1.0.6/', '1.0.5/'),
    URL_OK.replace('bablsoft/', 'someone/'),
    URL_OK.replace('https:', 'http:'),
    `${URL_OK}?x=1`,
    undefined,
  ]) assert.match(engineReleaseProblem({ url, fileName: JAR }), /engine url must be/);
  assert.match(engineReleaseProblem({ url: URL_OK, fileName: 'redis.jar' }), /engine fileName/);
});

test('the real catalog passes validation', () => {
  const root = fileURLToPath(new URL('../../..', import.meta.url));
  execFileSync(process.execPath, ['.github/scripts/validate-connectors.mjs'], { cwd: root });
});
