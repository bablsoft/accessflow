import { create } from 'zustand';
import * as authApi from '@/api/auth';
import type { AuthUser, LoginPayload } from '@/api/auth';
import { usePreferencesStore } from '@/store/preferencesStore';
import { claimOwner } from '@/store/preferencesSync';

interface AuthState {
  user: AuthUser | null;
  accessToken: string | null;
  setSession: (payload: LoginPayload) => void;
  /**
   * Patch the cached user in place (#926). The session payload only refreshes on login or token
   * refresh, so an admin flipping a governance domain would otherwise keep the old navigation
   * until their next refresh. No-ops when nobody is signed in.
   */
  patchUser: (patch: Partial<AuthUser>) => void;
  clear: () => void;
  login: (email: string, password: string, totpCode?: string) => Promise<void>;
  logout: () => Promise<void>;
  isAuthenticated: () => boolean;
}

function applyPreferredLanguage(user: AuthUser) {
  if (user.preferred_language) {
    usePreferencesStore.getState().setLanguage(user.preferred_language);
  }
}

export const useAuthStore = create<AuthState>((set, get) => ({
  user: null,
  accessToken: null,
  setSession: (payload) => {
    applyPreferredLanguage(payload.user);
    set({ user: payload.user, accessToken: payload.access_token });
  },
  patchUser: (patch) => set((s) => (s.user ? { user: { ...s.user, ...patch } } : s)),
  clear: () => set({ user: null, accessToken: null }),
  login: async (email, password, totpCode) => {
    const payload = await authApi.login(email, password, totpCode);
    applyPreferredLanguage(payload.user);
    set({ user: payload.user, accessToken: payload.access_token });
  },
  logout: async () => {
    try {
      await authApi.logout();
    } catch {
      // Best-effort: even if the network call fails, drop local state.
    }
    set({ user: null, accessToken: null });
  },
  isAuthenticated: () => get().user !== null,
}));

// A subscription rather than a line in each action, so no way of changing the user can miss it.
useAuthStore.subscribe((state, previous) => {
  if (state.user?.id !== previous.user?.id) {
    usePreferencesStore.getState().resetHelpChat();
    // Before the server copy arrives, and even when it never does: the previous user's theme and
    // layout must neither be shown to this one nor be uploaded into their document (#1504).
    const claimed = state.user && claimOwner(usePreferencesStore.getState(), state.user.id);
    if (claimed) usePreferencesStore.setState(claimed);
  }
});

// Exposed for Playwright E2E (e2e/) — already reachable via React DevTools, so no extra surface.
if (typeof window !== 'undefined') {
  (window as unknown as { __authStore?: typeof useAuthStore }).__authStore = useAuthStore;
}
