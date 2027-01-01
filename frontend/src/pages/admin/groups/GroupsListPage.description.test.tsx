import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp, ConfigProvider } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';

const { listGroups, createGroup, updateGroup } = vi.hoisted(() => ({
  listGroups: vi.fn(),
  createGroup: vi.fn(),
  updateGroup: vi.fn(),
}));
vi.mock('@/api/groups', async () => ({
  ...(await vi.importActual<typeof import('@/api/groups')>('@/api/groups')),
  listGroups,
  createGroup,
  updateGroup,
}));

const { GroupsListPage } = await import('./GroupsListPage');

const finance = {
  id: 'g-1',
  organization_id: 'org-1',
  name: 'Finance',
  description: 'Reviews prod-billing',
  member_count: 3,
  default_for_new_users: false,
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
};

function open() {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <ConfigProvider theme={{ token: { motion: false } }}>
          <AntdApp>
            <GroupsListPage />
          </AntdApp>
        </ConfigProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const submit = () =>
  fireEvent.click(document.querySelector('.ant-modal-footer .ant-btn-primary')!);

async function saveWithDescription(value: string) {
  open();
  const row = (await screen.findByText('Finance')).closest('tr')!;
  fireEvent.click(within(row).getByLabelText('Edit'));
  const description = await screen.findByLabelText('Description');
  expect(description).toHaveValue('Reviews prod-billing');
  fireEvent.change(description, { target: { value } });
  submit();
  await waitFor(() => expect(updateGroup).toHaveBeenCalled());
}

beforeEach(() => {
  listGroups.mockReset().mockResolvedValue({
    content: [finance],
    page: 0,
    size: 20,
    total_elements: 1,
    total_pages: 1,
  });
  createGroup.mockReset().mockResolvedValue(finance);
  updateGroup.mockReset().mockResolvedValue(finance);
});

describe('GroupsListPage — description', () => {
  it.each(['', '   '])('clears it with an empty string, never null, when saved as "%s"', async (value) => {
    await saveWithDescription(value);
    expect(updateGroup.mock.calls[0]).toEqual([
      'g-1',
      expect.objectContaining({ name: 'Finance', description: '' }),
    ]);
  });

  it('sends an edited description', async () => {
    await saveWithDescription('Reviews payroll');
    expect(updateGroup.mock.calls[0]![1]).toMatchObject({ description: 'Reviews payroll' });
  });

  it('creates a group without a description as null', async () => {
    open();
    await screen.findByText('Finance');
    fireEvent.click(screen.getByText('Create group'));
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'Payroll' } });
    submit();
    await waitFor(() => expect(createGroup).toHaveBeenCalled());
    expect(createGroup.mock.calls[0]![0]).toMatchObject({ name: 'Payroll', description: null });
  });
});
