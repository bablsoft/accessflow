import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { DatasourcePermission, DbType } from '@/types/api';

const listPermissions = vi.fn();
const listGroupPermissions = vi.fn();
const revokePermission = vi.fn();
const revokeGroupPermission = vi.fn();
const getDatasourceSchema = vi.fn();
const listUsers = vi.fn();
const listAllGroups = vi.fn();

vi.mock('@/api/datasources', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/datasources')>()),
  listPermissions: (...args: unknown[]) => listPermissions(...args),
  listGroupPermissions: (...args: unknown[]) => listGroupPermissions(...args),
  revokePermission: (...args: unknown[]) => revokePermission(...args),
  revokeGroupPermission: (...args: unknown[]) => revokeGroupPermission(...args),
  getDatasourceSchema: (...args: unknown[]) => getDatasourceSchema(...args),
}));
vi.mock('@/api/groups', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/groups')>()),
  listAllGroups: (...args: unknown[]) => listAllGroups(...args),
}));
vi.mock('@/api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/admin')>()),
  listUsers: (...args: unknown[]) => listUsers(...args),
}));

const { PermissionMatrix } = await import('../PermissionMatrix');

function permission(over: Partial<DatasourcePermission>): DatasourcePermission {
  return {
    id: 'perm-1',
    datasource_id: 'ds-1',
    user_id: 'u-analyst',
    user_email: 'analyst@example.com',
    user_display_name: 'Analyst',
    can_read: false,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    row_limit_override: null,
    allowed_schemas: null,
    allowed_tables: null,
    restricted_columns: null,
    denied_columns: null,
    expires_at: null,
    created_by: 'admin',
    created_at: '2026-05-01T00:00:00Z',
    ...over,
  };
}

function renderMatrix(dbType: DbType = 'POSTGRESQL') {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <AntdApp>
        <PermissionMatrix dsId="ds-1" dbType={dbType} maxRowsPerQuery={1000} />
      </AntdApp>
    </QueryClientProvider>,
  );
}

describe('PermissionMatrix', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockResolvedValue([]);
    revokePermission.mockResolvedValue(undefined);
    revokeGroupPermission.mockResolvedValue(undefined);
    listAllGroups.mockResolvedValue([]);
    getDatasourceSchema.mockResolvedValue({ schemas: [] });
    listUsers.mockResolvedValue({ content: [], page: 0, size: 100, total_elements: 0, total_pages: 0 });
  });

  it('revokes a user grant and reads the list again', async () => {
    listPermissions.mockResolvedValue([permission({ can_read: true })]);
    renderMatrix();
    const row = (await screen.findByText('analyst@example.com')).closest('tr')!;
    fireEvent.click(within(row).getByText('Revoke'));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Revoke' }));

    await waitFor(() => expect(revokePermission).toHaveBeenCalledWith('ds-1', 'perm-1'));
    await waitFor(() => expect(listPermissions).toHaveBeenCalledTimes(2));
  });

  describe('break-glass', () => {
    it('renders the break-glass column as enabled for a break-glass permission', async () => {
      listPermissions.mockResolvedValue([permission({ can_break_glass: true })]);
      renderMatrix();

      // Column header present (AntD renders a duplicate measure header with
      // scroll={{ x }}, so there are 2 matches).
      expect((await screen.findAllByText('Break-glass')).length).toBeGreaterThanOrEqual(1);
      // The analyst row has exactly one "on" cell — the break-glass column —
      // since read/write/DDL are all off. PermCell renders a check icon when on.
      const emailCell = await screen.findByText('analyst@example.com');
      const row = emailCell.closest('tr')!;
      expect(within(row).getAllByRole('img', { name: 'check' })).toHaveLength(1);
    });
  });

  describe('denied columns (#935)', () => {
    it('shows the denied-column count on a group permission row', async () => {
      listGroupPermissions.mockResolvedValue([
        {
          id: 'gp-1',
          datasource_id: 'ds-1',
          group_id: 'g-1',
          group_name: 'Analysts',
          member_count: 3,
          can_read: true,
          can_write: false,
          can_ddl: false,
          can_break_glass: false,
          row_limit_override: null,
          allowed_schemas: null,
          allowed_tables: null,
          restricted_columns: null,
          denied_columns: ['public.customer.ssn'],
          expires_at: null,
          created_by: 'admin',
          created_at: '2026-05-01T00:00:00Z',
        },
      ]);
      renderMatrix();

      const groupCell = await screen.findByText('Analysts');
      const row = groupCell.closest('tr')!;
      expect(within(row).getByText('1 column')).toBeInTheDocument();
    });

    it('shows the denied-column count on the permission row', async () => {
      listPermissions.mockResolvedValue([
        permission({
          can_read: true,
          denied_columns: ['public.customer.national_id', 'public.customer.ssn'],
        }),
      ]);
      renderMatrix();

      const emailCell = await screen.findByText('analyst@example.com');
      const row = emailCell.closest('tr')!;
      expect(within(row).getByText('2 columns')).toBeInTheDocument();
    });
  });

  describe('denied tables (#939)', () => {
    it('shows the denied-table count with schemas as schema.* on the permission row', async () => {
      listPermissions.mockResolvedValue([
        permission({ can_read: true, denied_schemas: ['hr'], denied_tables: ['crm.salary'] }),
      ]);
      renderMatrix();

      const emailCell = await screen.findByText('analyst@example.com');
      const row = emailCell.closest('tr')!;
      const tag = within(row).getByText('2 entries');
      fireEvent.mouseEnter(tag);
      expect(await screen.findByText('hr.*, crm.salary')).toBeInTheDocument();
    });

    it('shows a dash when a permission row denies no table', async () => {
      listPermissions.mockResolvedValue([permission({ can_read: true })]);
      renderMatrix();

      const emailCell = await screen.findByText('analyst@example.com');
      const row = emailCell.closest('tr')!;
      expect(screen.getAllByText('Denied tables').length).toBeGreaterThan(0);
      expect(screen.getAllByText('Denied columns').length).toBeGreaterThan(0);
      expect(within(row).getAllByText('—').length).toBeGreaterThanOrEqual(2);
    });

    it('shows the denied-table count on a group permission row', async () => {
      listGroupPermissions.mockResolvedValue([
        {
          id: 'gp-1',
          datasource_id: 'ds-1',
          group_id: 'g-1',
          group_name: 'Analysts',
          member_count: 3,
          can_read: true,
          can_write: false,
          can_ddl: false,
          can_break_glass: false,
          row_limit_override: null,
          allowed_schemas: null,
          allowed_tables: null,
          restricted_columns: null,
          denied_columns: null,
          denied_schemas: null,
          denied_tables: ['crm.salary'],
          expires_at: null,
          created_by: 'admin',
          created_at: '2026-05-01T00:00:00Z',
        },
      ]);
      renderMatrix();

      const groupCell = await screen.findByText('Analysts');
      const row = groupCell.closest('tr')!;
      expect(within(row).getByText('1 entry')).toBeInTheDocument();
    });
  });

  describe('denied query shapes (#940)', () => {
    it('shows the denied-shape count with labelled shapes on the permission row', async () => {
      listPermissions.mockResolvedValue([
        permission({ can_read: true, denied_shapes: ['JOIN', 'GROUP_BY'] }),
      ]);
      renderMatrix();

      const emailCell = await screen.findByText('analyst@example.com');
      const row = emailCell.closest('tr')!;
      const tag = within(row).getByText('2 shapes');
      fireEvent.mouseEnter(tag);
      expect(await screen.findByText('Join, GROUP BY')).toBeInTheDocument();
    });

    it('shows the denied-shape count on a group permission row', async () => {
      listGroupPermissions.mockResolvedValue([
        {
          id: 'gp-1',
          datasource_id: 'ds-1',
          group_id: 'g-1',
          group_name: 'Analysts',
          member_count: 3,
          can_read: true,
          can_write: false,
          can_ddl: false,
          can_break_glass: false,
          row_limit_override: null,
          allowed_schemas: null,
          allowed_tables: null,
          restricted_columns: null,
          denied_columns: null,
          denied_schemas: null,
          denied_tables: null,
          denied_shapes: ['WINDOW_FUNCTION'],
          expires_at: null,
          created_by: 'admin',
          created_at: '2026-05-01T00:00:00Z',
        },
      ]);
      renderMatrix();

      const groupCell = await screen.findByText('Analysts');
      const row = groupCell.closest('tr')!;
      expect(within(row).getByText('1 shape')).toBeInTheDocument();
    });
  });

  describe('bytes-scanned cap (#941)', () => {
    it('shows a grant cap in the permissions table of a warehouse', async () => {
      listPermissions.mockResolvedValue([
        permission({ can_read: true, bytes_scanned_limit_override: 3_000_000_000_000 }),
      ]);
      renderMatrix('BIGQUERY');

      expect(await screen.findByText('3 TB')).toBeInTheDocument();
      expect(screen.getAllByText('Bytes cap').length).toBeGreaterThan(0);
    });
  });

  describe('row limits (#946)', () => {
    it('marks an override above the datasource cap as clamped on both permission tables', async () => {
      listPermissions.mockResolvedValue([
        permission({ can_read: true, row_limit_override: 5000 }),
        permission({ id: 'perm-2', user_id: 'u-2', user_email: 'b@example.com', row_limit_override: 20 }),
        permission({ id: 'perm-3', user_id: 'u-3', user_email: 'c@example.com' }),
      ]);
      listGroupPermissions.mockResolvedValue([
        {
          id: 'gp-1',
          datasource_id: 'ds-1',
          group_id: 'grp-1',
          group_name: 'analysts',
          member_count: 2,
          can_read: true,
          can_write: false,
          can_ddl: false,
          can_break_glass: false,
          row_limit_override: 2000,
          allowed_schemas: null,
          allowed_tables: null,
          restricted_columns: null,
          denied_columns: null,
          expires_at: null,
          created_by: 'admin',
          created_at: '2026-05-01T00:00:00Z',
        },
      ]);
      renderMatrix();

      // One on the user table (5000), one on the group table (2000); 20 is under the cap.
      await waitFor(() => expect(screen.getAllByTestId('row-limit-clamped')).toHaveLength(2));
      const markers = screen.getAllByTestId('row-limit-clamped');
      expect(markers[0]).toHaveTextContent('clamped to 1,000');
      expect(screen.getAllByText('default').length).toBeGreaterThan(0);
    });
  });
});
