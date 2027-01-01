import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { Link, MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { User } from '@/types/api';

const listUsers = vi.fn();
const listInvitations = vi.fn();

vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return {
    ...actual,
    listUsers: (...args: unknown[]) => listUsers(...args),
    listInvitations: (...args: unknown[]) => listInvitations(...args),
  };
});

vi.mock('@/api/roles', () => ({
  listRoles: () =>
    Promise.resolve([
      {
        id: 'r-1',
        organization_id: 'org-1',
        name: 'ANALYST',
        description: null,
        system: true,
        permissions: [],
        assigned_user_count: 1,
        created_at: '2026-01-01T00:00:00Z',
        updated_at: '2026-01-01T00:00:00Z',
      },
    ]),
  roleKeys: { all: ['roles'] as const, lists: () => ['roles', 'list'] as const },
}));

vi.mock('@/components/admin/UserEffectiveAccessDrawer', () => ({
  UserEffectiveAccessDrawer: ({ user }: { user: User | null }) =>
    user ? <div data-testid="effective-access-drawer">{user.email}</div> : null,
}));

const { UsersPage } = await import('../UsersPage');

function user(partial: Partial<User>): User {
  return {
    id: 'u-1',
    email: 'alice@example.com',
    display_name: 'Alice',
    role: 'ANALYST',
    role_id: 'r-1',
    role_name: 'ANALYST',
    auth_provider: 'LOCAL',
    active: true,
    totp_enabled: false,
    last_login_at: null,
    preferred_language: null,
    created_at: '2026-01-01T00:00:00Z',
    principal_type: 'HUMAN',
    ...partial,
  };
}

function page(content: User[]) {
  return { content, page: 0, size: 20, total_elements: content.length, total_pages: 1 };
}

function wrap(node: ReactNode, url = '/admin/users') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <AntdApp>
          <Routes>
            <Route path="/admin/users" element={node} />
            <Route path="/admin/service-accounts/:id" element={<div>service-account-route</div>} />
          </Routes>
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('UsersPage — service accounts (#875)', () => {
  beforeEach(() => {
    listUsers.mockReset();
    listInvitations.mockReset();
    listInvitations.mockResolvedValue({ content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 });
    listUsers.mockResolvedValue(
      page([
        user({}),
        user({ id: 'sa-1', email: 'ci-bot@example.com', display_name: 'CI bot', principal_type: 'SERVICE_ACCOUNT' }),
      ]),
    );
  });

  it('lists people and service accounts together by default, badging the agents', async () => {
    render(wrap(<UsersPage />));

    const botRow = (await screen.findByText('CI bot')).closest('tr');
    expect(within(botRow!).getByTestId('principal-type-tag')).toHaveTextContent('Service account');
    const aliceRow = screen.getByText('Alice').closest('tr');
    expect(within(aliceRow!).queryByTestId('principal-type-tag')).not.toBeInTheDocument();
    expect(listUsers).toHaveBeenCalledWith({ page: 0, size: 20, sort: 'email,asc' });
    expect(screen.queryByText('SERVICE_ACCOUNT')).not.toBeInTheDocument();
  });

  it('filters by principal type server-side', async () => {
    render(wrap(<UsersPage />));
    await screen.findByText('CI bot');

    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'People and service accounts' }));
    fireEvent.click(await screen.findByTitle('Service accounts only'));

    await waitFor(() =>
      expect(listUsers).toHaveBeenCalledWith({
        page: 0,
        size: 20,
        sort: 'email,asc',
        principal_type: 'SERVICE_ACCOUNT',
      }),
    );
  });

  it('routes a service account to its own page instead of the user edit modal', async () => {
    render(wrap(<UsersPage />));
    const botRow = (await screen.findByText('CI bot')).closest('tr');

    fireEvent.click(within(botRow!).getByRole('button', { name: 'Edit' }));
    fireEvent.click(await screen.findByText('Manage this identity from Service accounts.'));

    expect(await screen.findByText('service-account-route')).toBeInTheDocument();
  });

  it('offers no Deactivate on a service account row', async () => {
    render(wrap(<UsersPage />));
    const botRow = (await screen.findByText('CI bot')).closest('tr');

    fireEvent.click(within(botRow!).getByRole('button', { name: 'Edit' }));
    await screen.findByText('Manage this identity from Service accounts.');
    expect(screen.queryByText('Deactivate')).not.toBeInTheDocument();
  });

  it('still offers Deactivate on a person row', async () => {
    render(wrap(<UsersPage />));
    const aliceRow = (await screen.findByText('Alice')).closest('tr');

    fireEvent.click(within(aliceRow!).getByRole('button', { name: 'Edit' }));
    expect(await screen.findByText('Deactivate')).toBeInTheDocument();
  });
});

describe('UsersPage — effective access (#946)', () => {
  beforeEach(() => {
    listUsers.mockReset();
    listInvitations.mockReset();
    listInvitations.mockResolvedValue({ content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 });
    listUsers.mockResolvedValue(page([user({})]));
    useAuthStore.setState({ user: null, accessToken: null });
  });

  function signInWith(permissions: string[]) {
    useAuthStore.setState({
      user: {
        id: 'admin-1',
        email: 'admin@example.com',
        display_name: 'Admin',
        role: 'ADMIN',
        role_id: null,
        permissions: permissions as never,
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: null,
      },
      accessToken: 'token',
    });
  }

  it('opens the explorer drawer for a permission manager', async () => {
    signInWith(['USER_MANAGE', 'DATASOURCE_PERMISSION_MANAGE']);
    render(wrap(<UsersPage />));
    const row = (await screen.findByText('Alice')).closest('tr');

    fireEvent.click(within(row!).getByRole('button', { name: 'Edit' }));
    fireEvent.click(await screen.findByText('Effective access'));

    expect(await screen.findByTestId('effective-access-drawer')).toHaveTextContent(
      'alice@example.com',
    );
  });

  it('hides the action without DATASOURCE_PERMISSION_MANAGE', async () => {
    signInWith(['USER_MANAGE']);
    render(wrap(<UsersPage />));
    const row = (await screen.findByText('Alice')).closest('tr');

    fireEvent.click(within(row!).getByRole('button', { name: 'Edit' }));
    await screen.findByText('Deactivate');
    expect(screen.queryByText('Effective access')).not.toBeInTheDocument();
  });
});

describe('UsersPage — text search (#1479)', () => {
  beforeEach(() => {
    listUsers.mockReset();
    listInvitations.mockReset();
    listInvitations.mockResolvedValue({ content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 });
    listUsers.mockResolvedValue({ ...page([user({})]), total_elements: 60, total_pages: 3 });
  });
  const box = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'Search name or email…' });

  it('sends ?q= to the server and shows whatever comes back', async () => {
    render(wrap(<UsersPage />, '/admin/users?q=bob%2Bqa%40example.com'));
    // The server decides: Alice is shown although the row does not contain the text.
    expect(await screen.findByText('Alice')).toBeInTheDocument();
    expect(box()).toHaveValue('bob+qa@example.com');
    expect(listUsers.mock.calls[0]![0]).toEqual({
      page: 0, size: 20, sort: 'email,asc', q: 'bob+qa@example.com',
    });
  });

  it('goes back to the first page for a new search', async () => {
    render(wrap(<UsersPage />, '/admin/users?page=2'));
    await screen.findByText('Alice');
    expect(listUsers.mock.calls[0]![0]).toMatchObject({ page: 2 });
    fireEvent.change(box(), { target: { value: ' bob ' } });
    fireEvent.keyDown(box(), { key: 'Enter', code: 'Enter' });
    await waitFor(() =>
      expect(listUsers.mock.lastCall![0]).toMatchObject({ page: 0, q: 'bob' }),
    );
  });

  it('ignores a ?q= longer than the server takes', async () => {
    render(wrap(<UsersPage />, `/admin/users?q=${'x'.repeat(101)}`));
    await screen.findByText('Alice');
    expect(listUsers.mock.calls[0]![0]).not.toHaveProperty('q');
    expect(box()).toHaveAttribute('maxlength', '100');
  });

  it('drops the other filters when a link names one person', async () => {
    render(
      wrap(
        <>
          <UsersPage />
          <Link to="/admin/users?q=alice">find alice</Link>
        </>,
      ),
    );
    await screen.findByText('Alice');
    fireEvent.mouseDown(screen.getByText('All providers'));
    fireEvent.click(await screen.findByTitle('SAML'));
    await waitFor(() => expect(screen.queryByText('Alice')).toBeNull());
    expect(screen.getByText('No users match your search or filters.')).toBeInTheDocument();

    fireEvent.click(screen.getByText('find alice'));
    expect(await screen.findByText('Alice')).toBeInTheDocument();
    expect(screen.getByText('Matching users: 60')).toBeInTheDocument();
  });
});

describe('UsersPage — tabs (#1493)', () => {
  const Url = () => {
    const { pathname, search } = useLocation();
    return <output data-testid="url">{pathname + search}</output>;
  };
  const page0 = { page: 0, size: 20, total_elements: 1, total_pages: 1 };
  const invitation = {
    id: 'inv-1', email: 'new@example.com', display_name: null, role: 'ANALYST', role_id: 'r-1',
    role_name: 'ANALYST', status: 'PENDING', groups: [], expires_at: '2026-06-01T00:00:00Z',
    accepted_at: null, revoked_at: null, invited_by_user_id: 'u-1',
    created_at: '2026-05-25T00:00:00Z',
  };
  const open = (url: string) => render(wrap(<><UsersPage /><Url /></>, url));

  beforeEach(() => {
    listUsers.mockReset().mockResolvedValue(page([user({})]));
    listInvitations.mockReset().mockResolvedValue({ ...page0, content: [invitation] });
    useAuthStore.setState({ user: null, accessToken: null });
  });

  it('opens the users by default and does not read the invitations', async () => {
    open('/admin/users');
    expect(await screen.findByText('Alice')).toBeInTheDocument();
    expect(listInvitations).not.toHaveBeenCalled();
  });

  it('opens the invitations from ?tab=invitations', async () => {
    open('/admin/users?tab=invitations&q=new');
    expect(await screen.findByText('new@example.com')).toBeInTheDocument();
    expect(listInvitations.mock.calls[0]![0]).toMatchObject({ q: 'new' });
    expect(listUsers).not.toHaveBeenCalled();
  });

  it('opens the users for an unknown tab', async () => {
    open('/admin/users?tab=nope');
    expect(await screen.findByText('Alice')).toBeInTheDocument();
  });

  it("does not carry one list's search into the other", async () => {
    open('/admin/users?q=alice&page=0');
    await screen.findByText('Alice');
    fireEvent.click(screen.getByText('Invitations'));
    await screen.findByText('new@example.com');
    expect(screen.getByTestId('url')).toHaveTextContent(/^\/admin\/users\?tab=invitations$/);
    expect(listInvitations.mock.calls[0]![0]).toEqual({ page: 0, size: 20 });

    fireEvent.click(screen.getByText('Users', { selector: '[role="tab"] *, [role="tab"]' }));
    await screen.findByText('Alice');
    expect(screen.getByTestId('url')).toHaveTextContent(/^\/admin\/users$/);
  });

  it('refreshes the open tab only', async () => {
    open('/admin/users?tab=invitations');
    await screen.findByText('new@example.com');
    fireEvent.click(screen.getByText('Refresh'));
    await waitFor(() => expect(listInvitations).toHaveBeenCalledTimes(2));
    expect(listUsers).not.toHaveBeenCalled();
  });

  it('opens the bulk invite from the menu next to the invite button', async () => {
    open('/admin/users');
    await screen.findByText('Alice');
    fireEvent.mouseEnter(document.querySelector('.ant-dropdown-trigger.ant-btn-primary')!);
    fireEvent.click(await screen.findByText('Invite several people'));
    expect(await screen.findByText('Who do you want to invite?')).toBeInTheDocument();
  });
});
