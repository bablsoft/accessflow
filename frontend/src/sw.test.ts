import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

// `sw.ts` is written against the worker's global scope and stays out of the app's type-check, so it
// is loaded through a glob, which TypeScript does not follow.
const loadWorker = Object.values(import.meta.glob('./sw.ts'))[0]!;

const ORIGIN = 'https://accessflow.test';
const ENTRY = '/assets/index-abc.js';

type Handler = (event: unknown) => void;

let stores: Map<string, Map<string, Response>>;
let network: ReturnType<typeof vi.fn<(input: string | { url: string }) => Promise<Response>>>;
let skipWaiting: ReturnType<typeof vi.fn>;

const pathOf = (input: string | { url: string }) =>
  new URL(typeof input === 'string' ? input : input.url, ORIGIN).pathname;

const fakeCaches = {
  keys: async () => [...stores.keys()],
  delete: async (name: string) => stores.delete(name),
  open: async (name: string) => {
    const store = stores.get(name) ?? new Map<string, Response>();
    stores.set(name, store);
    return {
      match: async (path: string) => store.get(path)?.clone(),
      put: async (path: string, response: Response) => void store.set(path, response),
    };
  },
};

const script = (body: string) =>
  new Response(body, { headers: { 'Content-Type': 'application/javascript' } });
const page = (body: string) => new Response(body, { headers: { 'Content-Type': 'text/html' } });
const SHELL = `<script type="module" src="${ENTRY}"></script>`;
const redirected = (response: Response) =>
  Object.defineProperty(response, 'redirected', { value: true });

/** Starts the worker of the release whose page has this revision. */
async function startWorker(revision = 'r1') {
  const handlers = new Map<string, Handler>();
  vi.stubGlobal('self', {
    __WB_MANIFEST: [
      { url: 'runtime-config.js', revision: 'c1' },
      { url: 'index.html', revision },
      { url: ENTRY.slice(1), revision: null },
      { url: 'assets/lazy-def.js', revision: null },
      { url: 'manifest.webmanifest', revision: 'm1' },
    ],
    location: { origin: ORIGIN },
    addEventListener: (type: string, handler: Handler) => handlers.set(type, handler),
    skipWaiting,
    clients: { claim: vi.fn() },
  });
  vi.resetModules();
  await loadWorker();

  const lifecycle = async (type: 'install' | 'activate') => {
    let work: Promise<unknown> = Promise.resolve();
    handlers.get(type)!({ waitUntil: (promise: Promise<unknown>) => (work = promise) });
    await work;
  };
  /** The worker's answer, or undefined when it leaves the request to the browser. */
  const request = async (url: string, init: { mode?: string; method?: string } = {}) => {
    let answer: Promise<Response> | undefined;
    const background: Promise<unknown>[] = [];
    handlers.get('fetch')!({
      request: { url: new URL(url, ORIGIN).href, mode: 'cors', method: 'GET', ...init },
      respondWith: (response: Promise<Response>) => (answer = response),
      waitUntil: (promise: Promise<unknown>) => background.push(promise),
    });
    const response = await answer;
    await Promise.all(background);
    return response;
  };
  return { lifecycle, request };
}

const goOffline = () => network.mockRejectedValue(new TypeError('Failed to fetch'));

describe('service worker', () => {
  beforeEach(() => {
    stores = new Map();
    skipWaiting = vi.fn();
    network = vi.fn(async (input) => {
      const path = pathOf(input);
      return path === '/' ? page(SHELL) : script(`network ${path}`);
    });
    vi.stubGlobal('fetch', network);
    vi.stubGlobal('caches', fakeCaches);
  });

  afterEach(() => vi.unstubAllGlobals());

  it('stores the page and the hashed assets only', async () => {
    const worker = await startWorker();
    await worker.lifecycle('install');

    expect([...stores.keys()]).toEqual(['accessflow-shell-r1']);
    expect([...stores.get('accessflow-shell-r1')!.keys()].sort()).toEqual([
      '/',
      ENTRY,
      '/assets/lazy-def.js',
    ]);
    expect(skipWaiting).toHaveBeenCalled();
  });

  it('serves the page and its assets without a network', async () => {
    const worker = await startWorker();
    await worker.lifecycle('install');
    goOffline();

    const shell = await worker.request('/reviews?tab=queries', { mode: 'navigate' });
    expect(await shell!.text()).toBe(SHELL);
    expect(await (await worker.request(ENTRY))!.text()).toBe(`network ${ENTRY}`);
  });

  it('prefers the network for the page', async () => {
    const worker = await startWorker();
    await worker.lifecycle('install');
    network.mockResolvedValue(page('newer shell'));

    const shell = await worker.request('/reviews', { mode: 'navigate' });
    expect(await shell!.text()).toBe('newer shell');
    goOffline();
    const stored = await worker.request('/reviews', { mode: 'navigate' });
    expect(await stored!.text()).toBe(SHELL);
  });

  it.each([
    ['an API call', '/api/v1/me', {}],
    ['an API address opened as a page', '/api/v1/auth/oauth2/authorize/github', { mode: 'navigate' }],
    ['the runtime configuration', '/runtime-config.js', {}],
    ['a file outside the manifest', '/assets/other-release.js', {}],
    ['another origin', `https://elsewhere.test${ENTRY}`, {}],
    ['a write', ENTRY, { method: 'POST' }],
  ])('leaves %s to the browser', async (_name, url, init) => {
    const worker = await startWorker();
    await worker.lifecycle('install');

    expect(await worker.request(url, init)).toBeUndefined();
  });

  it('stores an asset the install missed when a page first loads it', async () => {
    network.mockImplementation(async (input) => {
      if (pathOf(input) === ENTRY) throw new TypeError('Failed to fetch');
      return page(SHELL);
    });
    const worker = await startWorker();
    await worker.lifecycle('install');
    expect(stores.get('accessflow-shell-r1')!.has(ENTRY)).toBe(false);

    network.mockResolvedValue(script('entry'));
    expect(await (await worker.request(ENTRY))!.text()).toBe('entry');
    goOffline();
    expect(await (await worker.request(ENTRY))!.text()).toBe('entry');
  });

  it.each([
    ['an HTML answer', () => page('sign in')],
    ['a body of another type', () => Response.json({ error: 'maintenance' })],
    ['a body without a type', () => new Response(new Uint8Array([1]))],
    ['an error', () => new Response('gone', { status: 404 })],
    [
      'a script with an error status',
      () => new Response('x', { status: 503, headers: { 'Content-Type': 'text/javascript' } }),
    ],
    ['a redirected answer', () => redirected(script('elsewhere'))],
  ])('never stores %s under an asset URL', async (_name, answer) => {
    network.mockImplementation(async (input) => (pathOf(input) === '/' ? page(SHELL) : answer()));
    const worker = await startWorker();
    await worker.lifecycle('install');
    await worker.request(ENTRY);

    expect([...stores.get('accessflow-shell-r1')!.keys()]).toEqual(['/']);
  });

  it.each([
    ['of another release', () => page('<script src="/assets/index-old.js"></script>')],
    ['of a sign-in proxy', () => page('<form>sign in</form>')],
    ['reached through a redirect', () => redirected(page(SHELL))],
    ['with an error status', () => new Response(SHELL, { status: 502 })],
  ])('installs without a page %s and stores the right one later', async (_name, answer) => {
    network.mockImplementation(async (input) => (pathOf(input) === '/' ? answer() : script('x')));
    const worker = await startWorker();
    await worker.lifecycle('install');
    expect(skipWaiting).toHaveBeenCalled();
    expect(stores.get('accessflow-shell-r1')!.has('/')).toBe(false);

    network.mockResolvedValue(page(SHELL));
    await worker.request('/reviews', { mode: 'navigate' });
    goOffline();
    const shell = await worker.request('/dashboard', { mode: 'navigate' });
    expect(await shell!.text()).toBe(SHELL);
  });

  it('still loads assets when cache storage is unavailable', async () => {
    const worker = await startWorker();
    vi.stubGlobal('caches', { ...fakeCaches, open: async () => Promise.reject(new Error('quota')) });

    expect(await (await worker.request(ENTRY))!.text()).toBe(`network ${ENTRY}`);
  });

  it('deletes the caches of earlier releases once the new one is active', async () => {
    stores.set('accessflow-shell-v1', new Map());
    const first = await startWorker('r1');
    await first.lifecycle('install');
    const second = await startWorker('r2');
    await second.lifecycle('install');
    expect(stores.size).toBe(3);

    await second.lifecycle('activate');
    expect([...stores.keys()]).toEqual(['accessflow-shell-r2']);
  });
});
