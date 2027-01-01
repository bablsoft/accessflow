import { describe, expect, it } from 'vitest';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';

const SRC = path.resolve(__dirname, '..');

/**
 * `GET /admin/users` answers only USER_MANAGE and `GET /admin/groups` only GROUP_MANAGE. On a screen
 * opened by any other permission the call is a 403 and the select stays empty, most of them without an
 * error, so that screen must call `listUserOptions` / `listGroupOptions`. Add a file here only if it
 * makes the call with that permission alone.
 */
const MAY_LIST: Record<string, { module: string; files: string[] }> = {
  listUsers: {
    module: '@/api/admin',
    files: [
      'components/command/useEntitySearch.ts',
      'components/policies/SimulationUserSelect.tsx',
      'pages/admin/users/UsersTab.tsx',
    ],
  },
  listAllGroups: {
    module: '@/api/groups',
    files: ['pages/admin/users/BulkInviteDrawer.tsx', 'pages/admin/users/InviteByEmailModal.tsx'],
  },
  listGroups: {
    module: '@/api/groups',
    files: ['components/command/useEntitySearch.ts', 'pages/admin/groups/GroupsListPage.tsx'],
  },
};

describe('callers of the full user and group lists', () => {
  const sources = readdirSync(SRC, { recursive: true, encoding: 'utf8' })
    .filter((file) => /\.tsx?$/.test(file) && !/\.test\.tsx?$/.test(file))
    .map((file) => ({
      file: file.split(path.sep).join('/'),
      text: readFileSync(path.join(SRC, file), 'utf8'),
    }));

  it.each(Object.entries(MAY_LIST))(
    '%s is called only where the endpoint accepts the permission',
    (name, { module, files }) => {
      const imports = new RegExp(`import \\{[^}]*\\b${name}\\b[^}]*\\} from '${module}'`);
      const callers = sources.filter(({ text }) => imports.test(text)).map(({ file }) => file);

      expect(callers.sort()).toEqual(files);
    },
  );
});
