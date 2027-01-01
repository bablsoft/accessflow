import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp, ConfigProvider } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { UserGroup } from '@/types/api';

const { listGroups, getGroup, listGroupMembers, createGroup, updateGroup } = vi.hoisted(() => ({
  listGroups: vi.fn(),
  getGroup: vi.fn(),
  listGroupMembers: vi.fn(),
  createGroup: vi.fn(),
  updateGroup: vi.fn(),
}));
vi.mock('@/api/groups', async () => ({
  ...(await vi.importActual<typeof import('@/api/groups')>('@/api/groups')),
  listGroups,
  getGroup,
  listGroupMembers,
  createGroup,
  updateGroup,
}));

const { GroupsListPage } = await import('./GroupsListPage');
const { GroupDetailPage } = await import('./GroupDetailPage');

const group = (id: string, name: string, isDefault: boolean): UserGroup => ({
  id,
  organization_id: 'org-1',
  name,
  description: null,
  member_count: 3,
  default_for_new_users: isDefault,
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
});
const everyone = group('g-1', 'Everyone', true);
const finance = group('g-2', 'Finance', false);

function open(url = '/admin/groups') {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <ConfigProvider theme={{ token: { motion: false } }}>
          <AntdApp>
            <Routes>
              <Route path="/admin/groups" element={<GroupsListPage />} />
              <Route path="/admin/groups/:id" element={<GroupDetailPage />} />
            </Routes>
          </AntdApp>
        </ConfigProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const rowOf = async (name: string) => (await screen.findByText(name)).closest('tr')!;
const edit = async (name: string) =>
  fireEvent.click(within(await rowOf(name)).getByLabelText('Edit'));
const defaultSwitch = () => screen.getByRole('switch', { hidden: true });
const submit = () =>
  fireEvent.click(document.querySelector('.ant-modal-footer .ant-btn-primary')!);

beforeEach(() => {
  listGroups.mockReset().mockResolvedValue({
    content: [everyone, finance],
    page: 0,
    size: 20,
    total_elements: 2,
    total_pages: 1,
  });
  getGroup.mockReset().mockResolvedValue(everyone);
  listGroupMembers.mockReset().mockResolvedValue([]);
  createGroup.mockReset().mockResolvedValue(finance);
  updateGroup.mockReset().mockResolvedValue(finance);
});

describe('GroupsListPage — default groups (#1493)', () => {
  it('marks only the default groups', async () => {
    open();
    expect(within(await rowOf('Everyone')).getByTestId('default-group-tag')).toBeInTheDocument();
    expect(within(await rowOf('Finance')).queryByTestId('default-group-tag')).toBeNull();
  });

  it('creates a default group', async () => {
    open();
    await rowOf('Everyone');
    fireEvent.click(screen.getByText('Create group'));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Newcomers' } });
    expect(defaultSwitch()).not.toBeChecked();
    fireEvent.click(defaultSwitch());
    submit();
    await waitFor(() => expect(createGroup).toHaveBeenCalled());
    expect(createGroup.mock.calls[0]![0]).toEqual({
      name: 'Newcomers',
      description: null,
      default_for_new_users: true,
    });
  });

  it('keeps the flag when something else is edited', async () => {
    open();
    await edit('Everyone');
    const name = await screen.findByLabelText('Name');
    expect(defaultSwitch()).toBeChecked();
    fireEvent.change(name, { target: { value: 'All staff' } });
    submit();
    await waitFor(() => expect(updateGroup).toHaveBeenCalled());
    expect(updateGroup.mock.calls[0]).toEqual([
      'g-1',
      { name: 'All staff', description: '', default_for_new_users: true },
    ]);
  });

  it("puts the identity provider's refusal on the switch and keeps the dialog open", async () => {
    const response = {
      status: 409,
      statusText: '',
      headers: {},
      config: {} as never,
      data: {
        error: 'USER_GROUP_DEFAULT_SCIM_MANAGED',
        title: 'Conflict',
        detail: 'An identity provider manages this group.',
      },
    } as AxiosResponse;
    updateGroup.mockRejectedValue(
      new AxiosError('failed', undefined, undefined, undefined, response),
    );
    open();
    await edit('Finance');
    await screen.findByLabelText('Name');
    fireEvent.click(defaultSwitch());
    submit();
    const text = await screen.findByText('An identity provider manages this group.');
    expect(text.closest('.ant-form-item')).toContainElement(defaultSwitch());
  });
});

describe('GroupsListPage — description', () => {
  async function saveWithDescription(value: string) {
    const payroll = { ...group('g-3', 'Payroll', false), description: 'Reviews prod-billing' };
    listGroups.mockResolvedValue({
      content: [payroll],
      page: 0,
      size: 20,
      total_elements: 1,
      total_pages: 1,
    });
    open();
    await edit('Payroll');
    const description = await screen.findByLabelText('Description');
    expect(description).toHaveValue('Reviews prod-billing');
    fireEvent.change(description, { target: { value } });
    submit();
    await waitFor(() => expect(updateGroup).toHaveBeenCalled());
  }

  it.each(['', '   '])('clears it with an empty string, never null, when saved as "%s"', async (value) => {
    await saveWithDescription(value);
    expect(updateGroup.mock.calls[0]).toEqual([
      'g-3',
      { name: 'Payroll', description: '', default_for_new_users: false },
    ]);
  });

  it('sends an edited description', async () => {
    await saveWithDescription('Reviews payroll');
    expect(updateGroup.mock.calls[0]![1]).toMatchObject({ description: 'Reviews payroll' });
  });
});

describe('GroupDetailPage — default groups (#1493)', () => {
  it('marks a default group in the header', async () => {
    open('/admin/groups/g-1');
    expect(await screen.findByTestId('default-group-tag')).toHaveTextContent(
      'Default for new users',
    );
  });

  it('leaves any other group unmarked', async () => {
    getGroup.mockResolvedValue(finance);
    open('/admin/groups/g-2');
    await screen.findAllByText('Finance');
    expect(screen.queryByTestId('default-group-tag')).toBeNull();
  });
});
