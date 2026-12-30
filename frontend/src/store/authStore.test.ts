import { describe, expect, it, vi, beforeEach } from 'vitest';

const login = vi.fn();
const logout = vi.fn();
const refresh = vi.fn();
vi.mock('@/api/auth', () => ({
  login: (...a: unknown[]) => login(...a),
  logout: (...a: unknown[]) => logout(...a),
  refresh: (...a: unknown[]) => refresh(...a),
}));

import { useAuthStore } from './authStore';
import { usePreferencesStore } from './preferencesStore';

const sessionPayload = {
  access_token: 'tok',
  expires_in: 900,
  user: {
    id: 'u-1',
    email: 'a@b.com',
    display_name: 'A',
    role: 'ANALYST' as const,
    role_id: null,
    permissions: ['QUERY_SUBMIT_SELECT', 'QUERY_SUBMIT_DML'],
    auth_provider: 'LOCAL' as const,
    totp_enabled: false,
    platform_admin: false,
    preferred_language: null,
  },
};

describe('authStore', () => {
  beforeEach(() => {
    login.mockReset();
    logout.mockReset();
    refresh.mockReset();
    useAuthStore.getState().clear();
  });

  it('login writes user and access token into the store', async () => {
    login.mockResolvedValueOnce(sessionPayload);
    await useAuthStore.getState().login('a@b.com', 'secret');
    expect(useAuthStore.getState().user).toEqual(sessionPayload.user);
    expect(useAuthStore.getState().accessToken).toBe('tok');
    expect(useAuthStore.getState().isAuthenticated()).toBe(true);
  });

  it('login propagates errors and leaves the store unchanged', async () => {
    login.mockRejectedValueOnce(new Error('401'));
    await expect(useAuthStore.getState().login('a@b.com', 'wrong')).rejects.toThrow('401');
    expect(useAuthStore.getState().user).toBeNull();
    expect(useAuthStore.getState().accessToken).toBeNull();
  });

  it('logout clears the session even when the network call fails', async () => {
    useAuthStore.getState().setSession(sessionPayload);
    logout.mockRejectedValueOnce(new Error('500'));
    await useAuthStore.getState().logout();
    expect(useAuthStore.getState().user).toBeNull();
    expect(useAuthStore.getState().accessToken).toBeNull();
  });

  it('setSession + clear round-trip', () => {
    useAuthStore.getState().setSession(sessionPayload);
    expect(useAuthStore.getState().isAuthenticated()).toBe(true);
    useAuthStore.getState().clear();
    expect(useAuthStore.getState().isAuthenticated()).toBe(false);
  });

  describe('help chat drawer', () => {
    const bob = { ...sessionPayload, user: { ...sessionPayload.user, id: 'u-2' } };
    const helpChat = () => {
      const { helpChatOpen, activeHelpSessionId } = usePreferencesStore.getState();
      return { helpChatOpen, activeHelpSessionId };
    };

    beforeEach(() => {
      useAuthStore.getState().setSession(sessionPayload);
      usePreferencesStore.setState({ helpChatOpen: true, activeHelpSessionId: 'conversation-1' });
    });

    it.each([
      ['the user signs out', () => useAuthStore.getState().logout()],
      ['the session is cleared', () => useAuthStore.getState().clear()],
      ['a different user takes over', () => useAuthStore.getState().setSession(bob)],
    ])('is closed and forgets its conversation when %s', async (_case, change) => {
      await change();
      expect(helpChat()).toEqual({ helpChatOpen: false, activeHelpSessionId: null });
    });

    it('stays as it is on a token refresh and a profile change of the same user', () => {
      useAuthStore.getState().setSession({ ...sessionPayload, access_token: 'tok-2' });
      useAuthStore.getState().patchUser({ display_name: 'A2' });
      expect(helpChat()).toEqual({ helpChatOpen: true, activeHelpSessionId: 'conversation-1' });
    });
  });

  describe('synced preferences (#1504)', () => {
    const bob = { ...sessionPayload, user: { ...sessionPayload.user, id: 'u-2' } };
    const customised = { navPinned: ['audit'], syncOwner: 'u-1', syncDirty: ['nav.sidebar'] };
    const synced = () => {
      const { navPinned, syncOwner, syncDirty } = usePreferencesStore.getState();
      return { navPinned, syncOwner, syncDirty };
    };

    beforeEach(() => {
      useAuthStore.getState().setSession(sessionPayload);
      usePreferencesStore.setState(customised);
    });

    it('survive a sign-out and the next sign-in of the same user', async () => {
      await useAuthStore.getState().logout();
      expect(synced()).toEqual(customised);
      useAuthStore.getState().setSession(sessionPayload);
      expect(synced()).toEqual(customised);
    });

    it('go back to the defaults as soon as a different user signs in', async () => {
      await useAuthStore.getState().logout();
      useAuthStore.getState().setSession(bob);
      expect(synced()).toEqual({ navPinned: [], syncOwner: 'u-2', syncDirty: [] });
    });

    it('are stamped at sign-in, and kept, in a browser without an owner', async () => {
      await useAuthStore.getState().logout();
      usePreferencesStore.setState({ navPinned: ['audit'], syncOwner: null, syncDirty: [] });
      useAuthStore.getState().setSession(bob);
      expect(synced()).toEqual({ navPinned: ['audit'], syncOwner: 'u-2', syncDirty: [] });
    });
  });
});
