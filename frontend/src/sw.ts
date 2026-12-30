/// <reference lib="webworker" />
/*
 * AccessFlow service worker (AF-444). Built by vite-plugin-pwa (injectManifest), so it owns:
 *   - the app shell: precache the page and its hashed JS / CSS, so that a reload without a network
 *     starts the app, which then reports the server as unreachable. No API response is stored;
 *   - Web Push: render the one-tap review notification with approve/reject actions;
 *   - notificationclick: deep-link into /reviews/{id}/decide (carrying the chosen action) and
 *     focus an existing tab if one is open.
 *
 * Self-contained (no workbox-runtime imports) to keep the bundle tiny and the dependency surface
 * flat; `self.__WB_MANIFEST` is replaced at build time with the precache file list.
 */
declare const self: ServiceWorkerGlobalScope & {
  __WB_MANIFEST: { url: string; revision: string | null }[];
};

interface PushPayload {
  title?: string;
  body?: string;
  data?: { url?: string; queryId?: string };
  actions?: { action: string; title: string }[];
}

const PRECACHE = self.__WB_MANIFEST;

// The page names its hashed entry files, and those name every other chunk, so its revision changes
// with each release that changes an asset. A release therefore gets a cache of its own, and
// `activate` deletes the others.
const SHELL_CACHE = `accessflow-shell-${PRECACHE.find((entry) => entry.url === 'index.html')?.revision}`;
const SHELL_PAGE = '/';

// Only content-hashed files are served from the cache: the bytes behind such a URL never change.
// The manifest also lists files that can go stale under a fixed name, `runtime-config.js` above all.
const ASSET_PATHS = new Set(
  PRECACHE.filter((entry) => entry.url.startsWith('assets/')).map((entry) => `/${entry.url}`),
);

const isUsable = (response: Response) => response.ok && !response.redirected;

// A gateway can answer a script's URL with a page or an error body of its own. Served from the cache
// first, that would break the app until the next release.
const isAsset = (response: Response) =>
  isUsable(response) && /javascript|css/.test(response.headers.get('Content-Type') ?? '');

/**
 * Stores the page if it belongs to this release, that is, if every asset it names is in the
 * manifest. During a rollout the page can still come from the previous release, and a sign-in proxy
 * can answer with a page of its own.
 */
async function storePage(cache: Cache, response: Response): Promise<void> {
  if (!isUsable(response)) {
    return;
  }
  const html = await response.clone().text();
  const assets = html.match(/\/assets\/[^"']+\.(?:js|css)/g) ?? [];
  if (assets.length > 0 && assets.every((path) => ASSET_PATHS.has(path))) {
    await cache.put(SHELL_PAGE, response);
  }
}

/**
 * Best effort: Web Push needs the worker installed even when the cache cannot be filled. Whatever is
 * missed here is stored when a page load next brings it.
 */
async function precacheShell(): Promise<void> {
  const cache = await caches.open(SHELL_CACHE);
  await Promise.allSettled([
    fetch(SHELL_PAGE).then((response) => storePage(cache, response)),
    ...[...ASSET_PATHS].map(async (path) => {
      const response = await fetch(path);
      if (isAsset(response)) {
        await cache.put(path, response);
      }
    }),
  ]);
}

async function servePage(event: FetchEvent): Promise<Response> {
  try {
    const response = await fetch(event.request);
    const copy = response.clone();
    event.waitUntil(
      caches
        .open(SHELL_CACHE)
        .then((cache) => storePage(cache, copy))
        .catch(() => undefined),
    );
    return response;
  } catch {
    const cache = await caches.open(SHELL_CACHE);
    return (await cache.match(SHELL_PAGE)) ?? Response.error();
  }
}

async function serveAsset(event: FetchEvent, path: string): Promise<Response> {
  // Cache storage can be unavailable (quota, private mode); the network still works then.
  const cache = await caches.open(SHELL_CACHE).catch(() => undefined);
  const cached = await cache?.match(path, { ignoreVary: true }).catch(() => undefined);
  if (cached) {
    return cached;
  }
  const response = await fetch(event.request);
  if (cache && isAsset(response)) {
    event.waitUntil(cache.put(path, response.clone()).catch(() => undefined));
  }
  return response;
}

self.addEventListener('install', (event) => {
  event.waitUntil(precacheShell().then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) =>
        Promise.all(keys.filter((key) => key !== SHELL_CACHE).map((key) => caches.delete(key))),
      )
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const { request } = event;
  const url = new URL(request.url);
  if (request.method !== 'GET' || url.origin !== self.location.origin) {
    return;
  }
  if (request.mode === 'navigate') {
    // An API address opened as a page (a single sign-on redirect) is not the app.
    if (!url.pathname.startsWith('/api/')) {
      event.respondWith(servePage(event));
    }
  } else if (ASSET_PATHS.has(url.pathname)) {
    event.respondWith(serveAsset(event, url.pathname));
  }
});

self.addEventListener('push', (event) => {
  let payload: PushPayload = {};
  try {
    payload = (event.data?.json() as PushPayload | undefined) ?? {};
  } catch {
    payload = { body: event.data?.text() };
  }
  const data = payload.data ?? {};
  event.waitUntil(
    self.registration.showNotification(payload.title ?? 'AccessFlow', {
      body: payload.body ?? '',
      icon: '/pwa-icon.svg',
      badge: '/pwa-icon.svg',
      tag: data.queryId,
      data,
      actions: (payload.actions ?? []).map((a) => ({ action: a.action, title: a.title })),
    }),
  );
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const data = (event.notification.data ?? {}) as { url?: string };
  const base = data.url ?? '/reviews';
  const target = event.action ? `${base}?action=${event.action}` : base;
  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((clients) => {
      for (const client of clients) {
        if ('focus' in client) {
          void (client as WindowClient).navigate(target);
          return (client as WindowClient).focus();
        }
      }
      return self.clients.openWindow(target);
    }),
  );
});
