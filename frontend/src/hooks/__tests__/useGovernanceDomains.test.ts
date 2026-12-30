import { afterEach, describe, expect, it } from 'vitest';
import { renderHook } from '@testing-library/react';
import type { AuthUser } from '@/api/auth';
import { useAuthStore } from '@/store/authStore';
import {
  governanceDomainsOf,
  useGovernanceDomains,
  type GovernanceDomains,
} from '../useGovernanceDomains';

function user(overrides: Partial<AuthUser> = {}): AuthUser {
  return {
    id: 'u-1',
    email: 'u@example.com',
    display_name: 'U',
    role: 'ADMIN',
    role_id: null,
    permissions: [],
    auth_provider: 'LOCAL',
    totp_enabled: false,
    platform_admin: false,
    preferred_language: null,
    ...overrides,
  };
}

const ALL_ON: GovernanceDomains = {
  apis: true,
  deployments: true,
  accessRequests: true,
  erasureRequests: true,
};

afterEach(() => {
  useAuthStore.setState({ user: null, accessToken: null });
});

describe('governanceDomainsOf (#926)', () => {
  it('reads both flags off the signed-in user', () => {
    expect(governanceDomainsOf(user({ governs_apis: true, governs_deployments: false })))
      .toEqual({ ...ALL_ON, deployments: false });
    expect(governanceDomainsOf(user({ governs_apis: false, governs_deployments: true })))
      .toEqual({ ...ALL_ON, apis: false });
  });

  it('reads the two self-service flags off the signed-in user', () => {
    expect(
      governanceDomainsOf(user({ offers_access_requests: false, offers_erasure_requests: true })),
    ).toEqual({ ...ALL_ON, accessRequests: false });
    expect(
      governanceDomainsOf(user({ offers_access_requests: true, offers_erasure_requests: false })),
    ).toEqual({ ...ALL_ON, erasureRequests: false });
  });

  it('fails open when a flag is absent — a session issued before #926', () => {
    expect(governanceDomainsOf(user())).toEqual(ALL_ON);
    expect(governanceDomainsOf(user({ governs_apis: false })))
      .toEqual({ ...ALL_ON, apis: false });
    expect(governanceDomainsOf(user({ offers_erasure_requests: false })))
      .toEqual({ ...ALL_ON, erasureRequests: false });
  });

  it('fails open when nobody is signed in', () => {
    expect(governanceDomainsOf(null)).toEqual(ALL_ON);
    expect(governanceDomainsOf(undefined)).toEqual(ALL_ON);
  });
});

describe('useGovernanceDomains (#926)', () => {
  it('reads the flags from the auth store', () => {
    useAuthStore.setState({
      user: user({
        governs_apis: false,
        governs_deployments: true,
        offers_access_requests: false,
        offers_erasure_requests: true,
      }),
      accessToken: 't',
    });
    const { result } = renderHook(() => useGovernanceDomains());
    expect(result.current).toEqual({
      apis: false,
      deployments: true,
      accessRequests: false,
      erasureRequests: true,
    });
  });

  it('keeps the same record across renders while the flags are unchanged', () => {
    useAuthStore.setState({ user: user({ offers_access_requests: false }), accessToken: 't' });
    const { result, rerender } = renderHook(() => useGovernanceDomains());
    const first = result.current;
    rerender();
    expect(result.current).toBe(first);
  });

  it('defaults every domain on with no session', () => {
    const { result } = renderHook(() => useGovernanceDomains());
    expect(result.current).toEqual(ALL_ON);
  });
});
