import { describe, expect, it } from 'vitest';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';

const SRC = path.resolve(__dirname, '..');

/**
 * `GET /admin/roles` answers only ROLE_MANAGE, USER_MANAGE and SERVICE_ACCOUNT_MANAGE. On a screen
 * opened by any other permission the call is a 403 and the role select stays empty without an error,
 * so that screen must call `listRoleOptions`. Add a file here only if its route needs one of the three.
 */
const MAY_LIST_ROLES = [
  'components/serviceaccounts/ServiceAccountOverviewTab.tsx',
  'pages/admin/RolesPage.tsx',
  'pages/admin/UsersPage.tsx',
  'pages/admin/service-accounts/ServiceAccountsPage.tsx',
  'pages/admin/users/BulkInviteDrawer.tsx',
  'pages/admin/users/InviteByEmailModal.tsx',
  'pages/admin/users/UsersTab.tsx',
];

const IMPORTS_LIST_ROLES = /import \{[^}]*\blistRoles\b[^}]*\} from '@\/api\/roles'/;

describe('listRoles callers', () => {
  it('are only the screens whose permission the endpoint accepts', () => {
    const callers = readdirSync(SRC, { recursive: true, encoding: 'utf8' })
      .filter((file) => /\.tsx?$/.test(file) && !/\.test\.tsx?$/.test(file))
      .map((file) => file.split(path.sep).join('/'))
      .filter((file) => IMPORTS_LIST_ROLES.test(readFileSync(path.join(SRC, file), 'utf8')));

    expect(callers.sort()).toEqual(MAY_LIST_ROLES);
  }, 30_000);
});
