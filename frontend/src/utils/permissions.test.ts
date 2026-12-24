import { describe, expect, it, beforeEach } from 'vitest';
import { renderHook } from '@testing-library/react';
import {
  GOVERNANCE_PRESET_PERMISSIONS,
  PERMISSIONS,
  canManageGovernancePresets,
  hasAllPermissions,
  hasAnyPermission,
  hasPermission,
  useCanManageGovernancePresets,
  usePermission,
} from './permissions';
import { useAuthStore } from '@/store/authStore';
import type { AuthUser } from '@/api/auth';

function user(permissions: string[]): Pick<AuthUser, 'permissions'> {
  return { permissions };
}

describe('permissions', () => {
  it('exposes the full 49-entry catalog mirror', () => {
    expect(PERMISSIONS).toHaveLength(49);
    expect(new Set(PERMISSIONS).size).toBe(PERMISSIONS.length);
    expect(PERMISSIONS).toContain('EXPORT_POLICY_MANAGE');
    expect(PERMISSIONS).toContain('ROW_LIMIT_POLICY_MANAGE');
    expect(PERMISSIONS).toContain('DATA_BUDGET_MANAGE');
    expect(PERMISSIONS).toContain('AUDIT_SINK_MANAGE');
    expect(PERMISSIONS).toContain('SQL_REVIEW_MANAGE');
    expect(PERMISSIONS).toContain('SERVICE_ACCOUNT_MANAGE');
    expect(PERMISSIONS).toContain('SCHEMA_CHANGE_MANAGE');
    expect(PERMISSIONS).toContain('NETWORK_ZONE_MANAGE');
  });

  describe('hasPermission', () => {
    it('returns true when the user holds the permission', () => {
      expect(hasPermission(user(['QUERY_REVIEW']), 'QUERY_REVIEW')).toBe(true);
    });

    it('returns false when the user does not hold the permission', () => {
      expect(hasPermission(user(['QUERY_REVIEW']), 'USER_MANAGE')).toBe(false);
    });

    it('returns false for a null or undefined user', () => {
      expect(hasPermission(null, 'QUERY_REVIEW')).toBe(false);
      expect(hasPermission(undefined, 'QUERY_REVIEW')).toBe(false);
    });

    it('returns false when the permissions array is missing', () => {
      expect(
        hasPermission({ permissions: undefined as unknown as string[] }, 'QUERY_REVIEW'),
      ).toBe(false);
    });
  });

  describe('hasAnyPermission', () => {
    it('returns true when the user holds at least one of the permissions', () => {
      expect(
        hasAnyPermission(user(['AI_MANAGE']), ['USER_MANAGE', 'AI_MANAGE']),
      ).toBe(true);
    });

    it('returns false when the user holds none of the permissions', () => {
      expect(hasAnyPermission(user(['AI_MANAGE']), ['USER_MANAGE', 'ROLE_MANAGE'])).toBe(false);
    });

    it('returns false for an empty permission list', () => {
      expect(hasAnyPermission(user(['AI_MANAGE']), [])).toBe(false);
    });

    it('returns false for a null user', () => {
      expect(hasAnyPermission(null, ['AI_MANAGE'])).toBe(false);
    });
  });

  describe('usePermission', () => {
    beforeEach(() => {
      useAuthStore.setState({ user: null, accessToken: null });
    });

    it('reads the signed-in user from the auth store', () => {
      useAuthStore.setState({
        user: {
          id: 'u-1',
          email: 'a@b.c',
          display_name: 'A',
          role: 'ADMIN',
          role_id: null,
          permissions: ['ROLE_MANAGE'],
          auth_provider: 'LOCAL',
          totp_enabled: false,
          platform_admin: false,
          preferred_language: null,
        },
        accessToken: 'token',
      });
      const { result } = renderHook(() => usePermission('ROLE_MANAGE'));
      expect(result.current).toBe(true);
    });

    it('returns false when no user is signed in', () => {
      const { result } = renderHook(() => usePermission('ROLE_MANAGE'));
      expect(result.current).toBe(false);
    });
  });

  describe('canManageGovernancePresets (#1436)', () => {
    it('needs all three permissions, whichever one is missing', () => {
      expect(canManageGovernancePresets(user([...GOVERNANCE_PRESET_PERMISSIONS]))).toBe(true);
      for (const missing of GOVERNANCE_PRESET_PERMISSIONS) {
        const rest = GOVERNANCE_PRESET_PERMISSIONS.filter((p) => p !== missing);
        expect(canManageGovernancePresets(user(rest))).toBe(false);
      }
      expect(canManageGovernancePresets(null)).toBe(false);
    });

    it('is built on an all-of check', () => {
      expect(hasAllPermissions(user(['QUERY_REVIEW']), ['QUERY_REVIEW', 'USER_MANAGE'])).toBe(false);
      expect(
        hasAllPermissions(user(['QUERY_REVIEW', 'USER_MANAGE']), ['QUERY_REVIEW', 'USER_MANAGE']),
      ).toBe(true);
    });

    it('reads the signed-in user through the hook', () => {
      useAuthStore.setState({ user: null, accessToken: null });
      const signedOut = renderHook(() => useCanManageGovernancePresets());
      expect(signedOut.result.current).toBe(false);
      signedOut.unmount();
      useAuthStore.setState({
        user: user([...GOVERNANCE_PRESET_PERMISSIONS]) as AuthUser,
        accessToken: 't',
      });
      expect(renderHook(() => useCanManageGovernancePresets()).result.current).toBe(true);
      useAuthStore.setState({ user: null, accessToken: null });
    });
  });
});
