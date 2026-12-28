import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { DbType, User } from '@/types/api';

const grantPermission = vi.fn();
const grantGroupPermission = vi.fn();
const getDatasourceSchema = vi.fn();
const listUsers = vi.fn();
const listAllGroups = vi.fn();

vi.mock('@/api/datasources', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/datasources')>()),
  grantPermission: (...args: unknown[]) => grantPermission(...args),
  grantGroupPermission: (...args: unknown[]) => grantGroupPermission(...args),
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

const { GrantAccessModal } = await import('../GrantAccessModal');

const analystUser: User = {
  id: 'u-analyst',
  email: 'analyst@example.com',
  display_name: 'Analyst',
  role: 'ANALYST',
  role_id: null,
  role_name: 'ANALYST',
  auth_provider: 'LOCAL',
  active: true,
  totp_enabled: false,
  last_login_at: null,
  preferred_language: null,
  created_at: '2026-05-01T00:00:00Z',
};

const onClose = vi.fn();

async function openModal(dbType: DbType = 'POSTGRESQL') {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <AntdApp>
        <GrantAccessModal
          open
          dsId="ds-1"
          dbType={dbType}
          maxRowsPerQuery={1000}
          existingUserIds={[]}
          existingGroupIds={[]}
          onClose={onClose}
        />
      </AntdApp>
    </QueryClientProvider>,
  );
  return screen.findByRole('dialog');
}

async function selectAnalyst(dialog: HTMLElement) {
  const combobox = within(dialog).getByRole('combobox', { name: 'User' });
  fireEvent.mouseDown(combobox);
  fireEvent.click(await screen.findByText('Analyst (analyst@example.com)'));
}

function typeTag(dialog: HTMLElement, label: string, value: string) {
  const input = within(dialog).getByLabelText(label);
  fireEvent.change(input, { target: { value } });
  fireEvent.keyDown(input, { key: 'Enter', code: 'Enter', keyCode: 13 });
}

describe('GrantAccessModal', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    grantPermission.mockResolvedValue({});
    grantGroupPermission.mockResolvedValue({});
    listAllGroups.mockResolvedValue([]);
    getDatasourceSchema.mockResolvedValue({
      schemas: [{ name: 'crm', tables: [{ name: 'salary', columns: [], foreign_keys: [] }] }],
    });
    listUsers.mockResolvedValue({
      content: [analystUser],
      page: 0,
      size: 100,
      total_elements: 1,
      total_pages: 1,
    });
  });

  it('closes after a grant and stays open when the server refuses it', async () => {
    grantPermission.mockRejectedValueOnce(new Error('boom'));
    const dialog = await openModal();
    await selectAnalyst(dialog);

    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));
    expect(await screen.findByText('boom')).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
  });

  describe('break-glass', () => {
    it('defaults the break-glass switch off', async () => {
      const dialog = await openModal();

      const switches = within(dialog).getAllByRole('switch');
      // Order: read, write, ddl, break-glass.
      expect(switches).toHaveLength(4);
      expect(switches[3]).toHaveAttribute('aria-checked', 'false');
    });

    it('sends can_break_glass: true when the toggle is on', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      // read defaults on; turn break-glass on.
      fireEvent.click(within(dialog).getAllByRole('switch')[3]!);
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.can_break_glass).toBe(true);
      expect(input.can_read).toBe(true);
      expect(input.user_id).toBe('u-analyst');
    });

    it('blocks a break-glass-only grant (read/write/DDL all off)', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      const switches = within(dialog).getAllByRole('switch');
      fireEvent.click(switches[0]!); // read off (default was on)
      fireEvent.click(switches[3]!); // break-glass on
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await screen.findByText('Grant at least one of read, write, or DDL.');
      expect(grantPermission).not.toHaveBeenCalled();
    });
  });

  describe('denied columns (#935)', () => {
    it('sends the denied columns typed into the grant form', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      typeTag(dialog, 'Denied columns', 'public.customer.national_id');
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.denied_columns).toEqual(['public.customer.national_id']);
    });

    it('sends null when no column is denied', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.denied_columns).toBeNull();
    });

    it('refuses an unqualified denied column before calling the API', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      typeTag(dialog, 'Denied columns', 'national_id');
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      expect(
        await within(dialog).findByText('Use table.column or schema.table.column'),
      ).toBeInTheDocument();
      expect(grantPermission).not.toHaveBeenCalled();
    });

    it('hides the field for an engine without column-level blocking', async () => {
      const dialog = await openModal('MONGODB');

      expect(within(dialog).getByText('Restricted columns')).toBeInTheDocument();
      expect(within(dialog).queryByText('Denied columns')).not.toBeInTheDocument();
    });

    it('sends the denied columns on a group grant', async () => {
      listAllGroups.mockResolvedValue([
        {
          id: 'g-1',
          organization_id: 'org-1',
          name: 'Analysts',
          description: null,
          member_count: 3,
          created_at: '2026-05-01T00:00:00Z',
          updated_at: '2026-05-01T00:00:00Z',
        },
      ]);
      grantGroupPermission.mockReset();
      grantGroupPermission.mockResolvedValue({});
      const dialog = await openModal();

      fireEvent.click(within(dialog).getByText('Group'));
      const groupSelect = await within(dialog).findByRole('combobox', { name: 'Group' });
      fireEvent.mouseDown(groupSelect);
      fireEvent.click(await screen.findByText('Analysts'));
      typeTag(dialog, 'Denied columns', 'customer.ssn');
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantGroupPermission).toHaveBeenCalled());
      const input = grantGroupPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.group_id).toBe('g-1');
      expect(input.denied_columns).toEqual(['customer.ssn']);
    });
  });

  describe('denied tables (#939)', () => {
    it('sends the denied schemas and tables typed into the grant form', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      typeTag(dialog, 'Denied schemas', 'hr');
      typeTag(dialog, 'Denied tables', 'crm.salary');
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.denied_schemas).toEqual(['hr']);
      expect(input.denied_tables).toEqual(['crm.salary']);
    });

    it('sends null when nothing is denied', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.denied_schemas).toBeNull();
      expect(input.denied_tables).toBeNull();
    });

    it('offers schema-qualified table names for the denied tables field', async () => {
      const dialog = await openModal();

      await waitFor(() => expect(getDatasourceSchema).toHaveBeenCalled());
      fireEvent.mouseDown(within(dialog).getByLabelText('Denied tables'));
      expect((await screen.findAllByText('crm.salary')).length).toBeGreaterThan(0);
    });

    it('shows the field for engine-managed datasources too', async () => {
      const dialog = await openModal('MONGODB');

      expect(within(dialog).getByText('Denied tables')).toBeInTheDocument();
      expect(within(dialog).getByText('Denied schemas')).toBeInTheDocument();
    });

    it('refuses a denied table that could never match before calling the API', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      typeTag(dialog, 'Denied tables', 'sal*');
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      expect(
        await within(dialog).findByText('Use table, schema.table or schema.*'),
      ).toBeInTheDocument();
      expect(grantPermission).not.toHaveBeenCalled();
    });

    it('refuses a dotted denied schema before calling the API', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      typeTag(dialog, 'Denied schemas', 'analytics.hr');
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      expect(
        await within(dialog).findByText('Use a single schema name, without dots or wildcards'),
      ).toBeInTheDocument();
      expect(grantPermission).not.toHaveBeenCalled();
    });

    it('refuses more denied schemas than the backend accepts', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      const input = within(dialog).getByLabelText('Denied schemas');
      const entries = Array.from({ length: 51 }, (_v, i) => `s${i}`).join(',');
      fireEvent.change(input, { target: { value: `${entries},` } });
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      expect(await within(dialog).findByText('List at most 50 denied schemas')).toBeInTheDocument();
      expect(grantPermission).not.toHaveBeenCalled();
    });
  });

  describe('denied query shapes (#940)', () => {
    it('sends the denied shapes picked in the grant form', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      fireEvent.mouseDown(within(dialog).getByLabelText('Denied query shapes'));
      fireEvent.click(await screen.findByText('Subquery'));
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.denied_shapes).toEqual(['SUBQUERY']);
    });

    it('sends null when no shape is denied', async () => {
      const dialog = await openModal();

      await selectAnalyst(dialog);
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.denied_shapes).toBeNull();
    });

    it('hides the field for engine-managed datasources', async () => {
      const dialog = await openModal('MONGODB');

      expect(within(dialog).getByText('Denied tables')).toBeInTheDocument();
      expect(within(dialog).queryByText('Denied query shapes')).not.toBeInTheDocument();
    });
  });

  describe('bytes-scanned cap (#941)', () => {
    it('sends a grant-level cap on a warehouse and null when left empty', async () => {
      const dialog = await openModal('BIGQUERY');

      await selectAnalyst(dialog);
      fireEvent.change(within(dialog).getByLabelText('Bytes-scanned cap'), {
        target: { value: '500' },
      });
      fireEvent.click(within(dialog).getByRole('button', { name: /Grant access/ }));

      await waitFor(() => expect(grantPermission).toHaveBeenCalled());
      const input = grantPermission.mock.calls[0]![1] as Record<string, unknown>;
      expect(input.bytes_scanned_limit_override).toBe(500_000_000_000);
    });

    it('hides the grant-level cap on a relational datasource', async () => {
      const dialog = await openModal();

      expect(within(dialog).queryByLabelText('Bytes-scanned cap')).toBeNull();
    });
  });

  describe('row limits (#946)', () => {
    it('warns, without blocking, when the override is at or above the datasource cap', async () => {
      const dialog = await openModal();
      const input = within(dialog).getByLabelText('Row limit override');

      fireEvent.change(input, { target: { value: '5' } });
      expect(within(dialog).queryByTestId('grant-row-limit-no-effect')).not.toBeInTheDocument();

      fireEvent.change(input, { target: { value: '1000' } });
      expect(await within(dialog).findByTestId('grant-row-limit-no-effect')).toHaveTextContent(
        'Has no effect — the datasource already caps queries at 1,000 rows.',
      );
      expect(within(dialog).getByText(/only lower the datasource cap/)).toBeInTheDocument();
    });
  });
});
