import axios, { AxiosError, type InternalAxiosRequestConfig } from 'axios';
import { useAuthStore } from '@/store/authStore';
import { getApiBaseUrl } from '@/config/runtimeConfig';
import { getMessageApi } from '@/utils/messageBridge';
import { getNavigate } from '@/utils/navigationBridge';
import i18n from '@/i18n';
import * as authApi from './auth';

interface RetriableConfig extends InternalAxiosRequestConfig {
  _retried?: boolean;
  /** Who was signed in when the request was sent; a resend must not run as anyone else. */
  _userId?: string;
}

const AUTH_BYPASS_PATHS = [
  '/api/v1/auth/login',
  '/api/v1/auth/refresh',
  '/api/v1/auth/setup',
  '/api/v1/auth/setup-status',
];

const isAuthBypass = (url: string | undefined): boolean =>
  !!url && AUTH_BYPASS_PATHS.some((p) => url.endsWith(p));

const isRefreshUrl = (url: string | undefined): boolean =>
  !!url && url.endsWith('/api/v1/auth/refresh');

/**
 * Resolved API base URL — same value the axios client uses. Anything that needs to navigate
 * the browser to a backend route (OAuth2 authorize, redirect URI display) must use this so
 * dev-mode (no runtime config) doesn't silently route to the Vite dev server.
 */
export const apiBaseUrl = (): string => getApiBaseUrl();

export const apiClient = axios.create({
  baseURL: apiBaseUrl(),
  withCredentials: true,
  // Repeat array params as `?k=a&k=b` rather than axios's default `?k[]=a&k[]=b`. Spring binds a
  // `List<T>` @RequestParam from the repeated bare key and silently ignores the bracketed form —
  // the filter just stops filtering, with no error anywhere to notice.
  paramsSerializer: { indexes: null },
});

// Exposed for Playwright E2E (e2e/) — used to fire authenticated requests from inside the page.
if (typeof window !== 'undefined') {
  (window as unknown as { __apiClient?: typeof apiClient }).__apiClient = apiClient;
}

const currentUserId = (): string | undefined => useAuthStore.getState().user?.id;

apiClient.interceptors.request.use((config: RetriableConfig) => {
  if (isAuthBypass(config.url)) return config;
  const { accessToken } = useAuthStore.getState();
  if (accessToken) {
    config.headers.set('Authorization', `Bearer ${accessToken}`);
  }
  config._userId = currentUserId();
  return config;
});

const onRefreshFailure = () => {
  useAuthStore.getState().clear();
  getMessageApi()?.error(i18n.t('auth.session_expired'));
  // Soft SPA navigation via React Router keeps the AntD message portal
  // mounted, so the toast remains visible across the redirect. Falls back
  // to window.location.assign only when the bridge isn't bound (e.g. before
  // the React tree mounts).
  if (typeof window !== 'undefined' && window.location.pathname === '/login') {
    return;
  }
  const navigate = getNavigate();
  if (navigate) {
    navigate('/login', { replace: true });
  } else if (typeof window !== 'undefined') {
    window.location.assign('/login');
  }
};

let refreshPromise: Promise<void> | null = null;

/**
 * Refreshes the session it started from, and only that one: when the user signed out, or somebody
 * signed in, before the answer arrived, neither a new token nor a failure may touch the store.
 */
const runRefresh = async (): Promise<void> => {
  const startedFrom = useAuthStore.getState().accessToken;
  const sessionIsStillThere = () => useAuthStore.getState().accessToken === startedFrom;
  try {
    const payload = await authApi.refresh();
    if (sessionIsStillThere()) useAuthStore.getState().setSession(payload);
  } catch (error) {
    if (sessionIsStillThere()) onRefreshFailure();
    throw error;
  }
};

const isJsonContentType = (type: string | undefined): boolean =>
  !!type && /[/+]json\b/i.test(type);

/**
 * A `responseType: 'blob'` request receives its RFC 9457 error body as a Blob, which hides
 * `detail` / `error` from every extractor in `utils/apiErrors.ts`. Returns the parsed object when
 * the Blob (or, failing its own type, the response's content-type) is JSON; otherwise null.
 */
export async function parseBlobErrorBody(
  data: unknown,
  contentType?: string,
): Promise<Record<string, unknown> | null> {
  if (!(data instanceof Blob)) return null;
  if (!isJsonContentType(data.type || contentType)) return null;
  try {
    const parsed: unknown = JSON.parse(await data.text());
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

apiClient.interceptors.response.use(
  (response) => response,
  async (error: AxiosError) => {
    const response = error.response;
    if (response?.data instanceof Blob) {
      const header = response.headers?.['content-type'];
      const parsed = await parseBlobErrorBody(
        response.data,
        typeof header === 'string' ? header : undefined,
      );
      if (parsed) response.data = parsed;
    }
    return Promise.reject(error);
  },
);

apiClient.interceptors.response.use(
  (response) => response,
  async (error: AxiosError) => {
    const original = error.config as RetriableConfig | undefined;
    if (
      !original ||
      error.response?.status !== 401 ||
      original._retried ||
      isRefreshUrl(original.url) ||
      isAuthBypass(original.url) ||
      original._userId !== currentUserId()
    ) {
      return Promise.reject(error);
    }
    original._retried = true;
    refreshPromise ??= runRefresh().finally(() => {
      refreshPromise = null;
    });
    await refreshPromise;
    // Tabs share the refresh cookie, so the refresh can answer with whoever signed in last. The
    // resend takes its token from the store and would run this user's action as that one.
    if (original._userId !== currentUserId()) return Promise.reject(error);
    return apiClient(original);
  },
);
