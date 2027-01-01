import { App as AntdApp } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import '@/i18n';

vi.mock('@/api/groups', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/groups')>()),
  getGroup: () => Promise.resolve({ id: 'g-1', name: 'Billing', description: null }),
  listGroupMembers: () =>
    Promise.resolve([
      { user_id: 'u-1', email: 'alice@example.com', display_name: 'Alice', source: 'MANUAL' },
    ]),
}));
vi.mock('@/api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/admin')>()),
  listUserOptions: () =>
    Promise.resolve([
      { id: 'u-1', email: 'alice@example.com', display_name: 'Alice', principal_type: 'HUMAN' },
      { id: 'u-2', email: 'bob@example.com', display_name: 'Bob', principal_type: 'HUMAN' },
    ]),
}));

const { GroupDetailPage } = await import('./GroupDetailPage');

describe('GroupDetailPage', () => {
  it('offers the users who are not members yet', async () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <AntdApp>
          <MemoryRouter initialEntries={['/admin/groups/g-1']}>
            <Routes>
              <Route path="/admin/groups/:id" element={<GroupDetailPage />} />
            </Routes>
          </MemoryRouter>
        </AntdApp>
      </QueryClientProvider>,
    );
    expect(await screen.findByText('alice@example.com')).toBeInTheDocument();

    fireEvent.click(screen.getByText('Add member'));
    const input = await waitFor(() => {
      const el = document.querySelector('.ant-modal #userId');
      expect(el).toBeTruthy();
      return el!;
    });
    fireEvent.mouseDown(input);

    await waitFor(() =>
      expect(
        [...document.querySelectorAll('.ant-select-item-option')].map((o) => o.textContent),
      ).toEqual(['Bob (bob@example.com)']),
    );
  });
});
