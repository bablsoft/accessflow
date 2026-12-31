import { describe, expect, it } from 'vitest';
import type { TFunction } from 'i18next';
import type { AuthUser } from '@/api/auth';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import type { Permission } from '@/utils/permissions';
import { navEntryVisible, resolvePersonas, visibleNavItem } from '../personas';

const t = ((key: string) => key) as unknown as TFunction;

const user = (permissions: Permission[], role = 'Night shift'): AuthUser => ({
  id: 'u-1',
  email: 'ada@example.com',
  display_name: 'Ada',
  role,
  role_id: null,
  permissions,
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
});

describe('resolvePersonas', () => {
  it('makes a custom role that only reviews a reviewer, not a requester', () => {
    expect(resolvePersonas(user(['QUERY_REVIEW']), t)).toEqual({
      requester: false,
      reviewer: true,
      admin: false,
    });
  });

  it('makes a read-only submitter a requester, through the access request page', () => {
    const reader = user(['QUERY_SUBMIT_SELECT']);
    expect(navEntryVisible(reader, t, 'editor')).toBe(false);
    expect(navEntryVisible(reader, t, 'request-access')).toBe(true);
    expect(resolvePersonas(reader, t)).toEqual({ requester: true, reviewer: false, admin: false });
  });

  it('does not count the access request page while the organization has it switched off', () => {
    const reader = { ...user(['QUERY_SUBMIT_SELECT']), offers_access_requests: false };
    expect(navEntryVisible(reader, t, 'request-access')).toBe(false);
    expect(resolvePersonas(reader, t).requester).toBe(false);
  });

  it('makes a role that sees the editor but not the access request page a requester', () => {
    const writer = user(['QUERY_SUBMIT_DML']);
    expect(navEntryVisible(writer, t, 'request-access')).toBe(false);
    expect(resolvePersonas(writer, t).requester).toBe(true);
  });

  it('adds up to all three for the system administrator', () => {
    expect(resolvePersonas(user(SYSTEM_ROLE_PERMISSIONS.ADMIN, 'ADMIN'), t)).toEqual({
      requester: true,
      reviewer: true,
      admin: true,
    });
  });

  it('never follows the role name', () => {
    const none = { requester: false, reviewer: false, admin: false };
    expect(resolvePersonas(user([], 'ADMIN'), t)).toEqual(none);
    expect(resolvePersonas(user([], 'REVIEWER'), t)).toEqual(none);
  });
});

describe('navEntryVisible', () => {
  it('is false for an entry that does not exist', () => {
    expect(navEntryVisible(user(SYSTEM_ROLE_PERMISSIONS.ADMIN), t, 'nope')).toBe(false);
  });
});

describe('visibleNavItem', () => {
  it('returns the entry the sidebar shows, and nothing for one it does not', () => {
    const reader = user(['QUERY_SUBMIT_SELECT']);
    expect(visibleNavItem(reader, t, 'dashboard')).toMatchObject({
      to: '/dashboard',
      label: 'nav.dashboard',
    });
    expect(visibleNavItem(reader, t, 'users')).toBeUndefined();
    expect(visibleNavItem(reader, t, 'no-such-page')).toBeUndefined();
  });
});
