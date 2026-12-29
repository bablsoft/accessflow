import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { useAuthStore } from '@/store/authStore';

const updateProfile = vi.fn();
vi.mock('@/api/me', () => ({
  updateProfile: (...args: unknown[]) => updateProfile(...args),
  meKeys: { current: ['me'] as const },
}));

const { DisplayNameForm } = await import('../DisplayNameForm');

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <AntdApp>{node}</AntdApp>
    </QueryClientProvider>
  );
}

const profile = {
  id: 'u-1',
  email: 'alice@example.com',
  display_name: 'Alice',
  role: 'ANALYST' as const,
  auth_provider: 'LOCAL' as const,
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
};

const signIn = (id: string, displayName: string) => {
  const user: AuthUser = {
    ...profile,
    id,
    display_name: displayName,
    role_id: null,
    permissions: [],
  };
  useAuthStore
    .getState()
    .setSession({ access_token: `${id}-token`, expires_in: 900, user });
};

describe('DisplayNameForm', () => {
  beforeEach(() => {
    updateProfile.mockReset();
    useAuthStore.getState().clear();
  });

  it('submits the new display name', async () => {
    updateProfile.mockResolvedValueOnce({ ...profile, display_name: 'Alice Updated' });
    render(wrap(<DisplayNameForm profile={profile} />));

    const input = screen.getByLabelText('Display name') as HTMLInputElement;
    fireEvent.change(input, { target: { value: 'Alice Updated' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(updateProfile).toHaveBeenCalledWith({ display_name: 'Alice Updated' }),
    );
  });

  it('shows a validation error when the field is empty', async () => {
    render(wrap(<DisplayNameForm profile={profile} />));

    const input = screen.getByLabelText('Display name') as HTMLInputElement;
    fireEvent.change(input, { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('Display name is required.')).toBeInTheDocument();
    expect(updateProfile).not.toHaveBeenCalled();
  });

  it('shows the new name in the session', async () => {
    signIn('u-1', 'Alice');
    updateProfile.mockResolvedValueOnce({ ...profile, display_name: 'Alice Updated' });
    render(wrap(<DisplayNameForm profile={profile} />));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(useAuthStore.getState().user?.display_name).toBe('Alice Updated'),
    );
    expect(useAuthStore.getState().accessToken).toBe('u-1-token');
  });

  it.each([
    ['another user signed in', () => signIn('u-2', 'Bob'), 'u-2', 'Bob'],
    ['nobody is signed in', () => {}, undefined, undefined],
  ])('leaves the session alone when a save finishes after %s', async (_case, next, id, name) => {
    signIn('u-1', 'Alice');
    let finishSave: (saved: typeof profile) => void = () => {};
    updateProfile.mockReturnValueOnce(
      new Promise((resolve) => {
        finishSave = resolve;
      }),
    );
    const { unmount } = render(wrap(<DisplayNameForm profile={profile} />));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProfile).toHaveBeenCalled());

    unmount();
    useAuthStore.getState().clear();
    next();
    await act(async () => {
      finishSave({ ...profile, display_name: 'Alice Updated' });
      await new Promise((resolve) => setTimeout(resolve, 0));
    });

    expect(useAuthStore.getState().user?.id).toBe(id);
    expect(useAuthStore.getState().user?.display_name).toBe(name);
  });
});
