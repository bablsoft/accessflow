import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { AxiosError, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios';
import { QueryClientProvider, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { MemoryRouter, Outlet, useNavigate } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from '@/App';
import type { AuthUser, LoginPayload } from '@/api/auth';
import { apiClient } from '@/api/client';
import { createQueryClient } from '@/api/queryClient';
import { useConfirm } from '@/components/layout/useConfirm';
import { useAuthStore } from '@/store/authStore';
import { useSetupStore } from '@/store/setupStore';

const { deleteGrant, fetchGrants, saveGrants } = vi.hoisted(() => ({
  deleteGrant: vi.fn(),
  fetchGrants: vi.fn<() => Promise<string>>(),
  saveGrants: vi.fn<() => Promise<string>>(),
}));

vi.mock('@/layouts/AppLayout', () => ({ AppLayout: () => <Outlet /> }));

vi.mock('@/pages/auth/LoginPage', () => ({
  LoginPage: function StubLoginPage() {
    const navigate = useNavigate();
    const login = useAuthStore((s) => s.login);
    return (
      <button
        type="button"
        onClick={() => void login('bob@example.com', 'secret').then(() => navigate('/queries'))}
      >
        sign in as bob
      </button>
    );
  },
}));

// Stands in for any signed-in page: a query key that does not name the user, a mutation that writes
// its answer straight into the cache, and an action behind a confirm.
vi.mock('@/pages/queries/QueryListPage', () => ({
  QueryListPage: function StubGrantsPage() {
    const queryClient = useQueryClient();
    const confirm = useConfirm();
    const { data } = useQuery({ queryKey: ['grants'], queryFn: fetchGrants });
    const save = useMutation({
      mutationFn: saveGrants,
      onSuccess: (saved) => queryClient.setQueryData(['grants'], saved),
    });
    return (
      <>
        <p data-testid="grants">{data ?? 'loading'}</p>
        <button type="button" onClick={() => save.mutate()}>
          save
        </button>
        <button type="button" onClick={() => confirm({ title: 'Delete grant?', onOk: deleteGrant })}>
          delete
        </button>
      </>
    );
  },
}));

const session = (id: string, token = `${id}-token`): LoginPayload => {
  const user: AuthUser = {
    id,
    email: `${id}@example.com`,
    display_name: id,
    role: 'CUSTOM',
    role_id: null,
    permissions: [],
    auth_provider: 'LOCAL',
    totp_enabled: false,
    platform_admin: false,
    preferred_language: null,
  };
  return { access_token: token, expires_in: 900, user };
};

/** The fake server: which access token it accepts, and whose session the refresh cookie holds. */
const server: { validToken: string | null; cookie: LoginPayload | null } = {
  validToken: null,
  cookie: null,
};

apiClient.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
  const answer = (status: number, data: unknown = {}): AxiosResponse => {
    const response = { data, status, statusText: '', headers: {}, config };
    if (status >= 400) {
      throw new AxiosError(`status ${status}`, 'ERR_BAD_REQUEST', config, null, response);
    }
    return response;
  };
  switch (config.url) {
    case '/api/v1/auth/login':
      return answer(200, session('bob'));
    case '/api/v1/auth/logout':
      return answer(204);
    case '/api/v1/auth/refresh':
      return server.cookie ? answer(200, server.cookie) : answer(401);
    default:
      return answer(
        config.headers.get('Authorization') === `Bearer ${server.validToken}` ? 200 : 401,
      );
  }
};

/** Alice is signed in with her grants on screen, still fresh in the cache. */
async function renderAsAlice() {
  fetchGrants.mockResolvedValueOnce('alice grants');
  useAuthStore.getState().setSession(session('alice'));
  render(
    <QueryClientProvider client={createQueryClient()}>
      <MemoryRouter initialEntries={['/queries']}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  expect(await screen.findByText('alice grants')).toBeInTheDocument();
}

async function signInAsBob() {
  fireEvent.click(await screen.findByRole('button', { name: 'sign in as bob' }));
  expect(await screen.findByTestId('grants')).toBeInTheDocument();
  expect(useAuthStore.getState().user?.id).toBe('bob');
}

describe('server data cached for one signed-in user', () => {
  beforeEach(() => {
    // Every fetch after Alice's stays pending, so only cached data could fill the page.
    fetchGrants.mockReset().mockImplementation(() => new Promise(() => {}));
    saveGrants.mockReset();
    server.validToken = null;
    server.cookie = null;
    useAuthStore.getState().clear();
    useSetupStore.setState({ setupRequired: false });
  });

  it('is gone for the next user after a logout', async () => {
    await renderAsAlice();
    await act(() => useAuthStore.getState().logout());
    await signInAsBob();

    expect(screen.getByTestId('grants')).toHaveTextContent('loading');
    // The page can be on screen before the effect that starts its fetch has run.
    await waitFor(() => expect(fetchGrants).toHaveBeenCalledTimes(2));
  });

  it('is gone for the next user after a failed refresh', async () => {
    await renderAsAlice();
    await act(async () => {
      await expect(apiClient.get('/api/v1/anything')).rejects.toThrow('status 401');
    });
    await signInAsBob();

    expect(screen.getByTestId('grants')).toHaveTextContent('loading');
    // The page can be on screen before the effect that starts its fetch has run.
    await waitFor(() => expect(fetchGrants).toHaveBeenCalledTimes(2));
  });

  it('leaves the open page when a refresh answers with a different user', async () => {
    await renderAsAlice();
    // Bob signed in from another tab, which replaced the refresh cookie the tabs share.
    server.validToken = 'bob-token';
    server.cookie = session('bob');
    await act(async () => {
      await expect(apiClient.get('/api/v1/anything')).rejects.toThrow('status 401');
    });

    expect(useAuthStore.getState().user?.id).toBe('bob');
    expect(screen.getByTestId('grants')).toHaveTextContent('loading');
    expect(fetchGrants).toHaveBeenCalledTimes(2);
  });

  it('cannot be written by a request that finishes after the next user signed in', async () => {
    let finishSave: (saved: string) => void = () => {};
    saveGrants.mockReturnValueOnce(
      new Promise((resolve) => {
        finishSave = resolve;
      }),
    );
    await renderAsAlice();
    fireEvent.click(screen.getByRole('button', { name: 'save' }));
    await waitFor(() => expect(saveGrants).toHaveBeenCalled());
    await act(() => useAuthStore.getState().logout());
    await signInAsBob();
    await act(async () => {
      finishSave('alice grants, edited');
      // TanStack Query tells its observers on a timer, so give a late write time to reach the page.
      await new Promise((resolve) => setTimeout(resolve, 50));
    });

    expect(screen.getByTestId('grants')).toHaveTextContent('loading');
  });

  it('survives a token refresh and a profile change of the same user', async () => {
    await renderAsAlice();
    const page = screen.getByTestId('grants');
    server.validToken = 'alice-token-2';
    server.cookie = session('alice', 'alice-token-2');
    await act(async () => {
      await apiClient.get('/api/v1/anything');
    });
    act(() => useAuthStore.getState().patchUser({ display_name: 'Alice L.' }));

    expect(useAuthStore.getState().accessToken).toBe('alice-token-2');
    // The same node, not an equal one: the page was not mounted again either.
    expect(screen.getByTestId('grants')).toBe(page);
    expect(page).toHaveTextContent('alice grants');
    expect(fetchGrants).toHaveBeenCalledTimes(1);
  });
});

describe('a confirm opened by one signed-in user', () => {
  async function openConfirmAsAlice() {
    await renderAsAlice();
    fireEvent.click(screen.getByRole('button', { name: 'delete' }));
    expect(await screen.findByRole('dialog', { name: 'Delete grant?' })).toBeInTheDocument();
  }

  beforeEach(() => {
    deleteGrant.mockReset();
    fetchGrants.mockReset().mockImplementation(() => new Promise(() => {}));
    server.validToken = null;
    server.cookie = null;
    useAuthStore.getState().clear();
    useSetupStore.setState({ setupRequired: false });
  });

  it('is closed when a refresh answers with a different user', async () => {
    await openConfirmAsAlice();
    server.validToken = 'bob-token';
    server.cookie = session('bob');
    await act(async () => {
      await apiClient.get('/api/v1/anything').catch(() => undefined);
    });

    expect(useAuthStore.getState().user?.id).toBe('bob');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('is closed by a logout', async () => {
    await openConfirmAsAlice();
    await act(() => useAuthStore.getState().logout());

    expect(await screen.findByRole('button', { name: 'sign in as bob' })).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('is closed by a failed refresh, which still says that the session expired', async () => {
    await openConfirmAsAlice();
    await act(async () => {
      await expect(apiClient.get('/api/v1/anything')).rejects.toThrow('status 401');
    });

    expect(await screen.findByText('Session expired')).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('stays open, and works, across a token refresh of the same user', async () => {
    await openConfirmAsAlice();
    server.validToken = 'alice-token-2';
    server.cookie = session('alice', 'alice-token-2');
    await act(async () => {
      await apiClient.get('/api/v1/anything');
    });

    fireEvent.click(screen.getByRole('button', { name: 'Delete' }));
    await waitFor(() => expect(deleteGrant).toHaveBeenCalledTimes(1));
  });
});
