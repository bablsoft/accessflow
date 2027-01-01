import { Fragment, StrictMode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp, ConfigProvider } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { RoleSummary, UserGroup } from '@/types/api';

const { createInvitation, listRoles, listAllGroups } = vi.hoisted(() => ({
  createInvitation: vi.fn(),
  listRoles: vi.fn(),
  listAllGroups: vi.fn(),
}));
vi.mock('@/api/admin', async () => ({
  ...(await vi.importActual<typeof import('@/api/admin')>('@/api/admin')),
  createInvitation,
}));
vi.mock('@/api/roles', async () => ({
  ...(await vi.importActual<typeof import('@/api/roles')>('@/api/roles')),
  listRoles,
}));
vi.mock('@/api/groups', async () => ({
  ...(await vi.importActual<typeof import('@/api/groups')>('@/api/groups')),
  listAllGroups,
}));

const { InviteByEmailModal } = await import('./InviteByEmailModal');

const at = '2026-01-01T00:00:00Z';
const role = (id: string, name: string): RoleSummary => ({
  id,
  organization_id: 'org-1',
  name,
  description: null,
  system: true,
  permissions: [],
  assigned_user_count: 0,
  created_at: at,
  updated_at: at,
});
const roles = [role('r-admin', 'ADMIN'), role('r-analyst', 'ANALYST')];
const group = (n: number, isDefault = false): UserGroup => ({
  id: `g-${n}`,
  organization_id: 'org-1',
  name: `Team ${n}`,
  description: null,
  member_count: 0,
  default_for_new_users: isDefault,
  created_at: at,
  updated_at: at,
});

function refusal(status: number, data: unknown): AxiosError {
  const response = { data, status, statusText: '', headers: {}, config: {} as never };
  return new AxiosError('failed', undefined, undefined, undefined, response as AxiosResponse);
}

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

const onClose = vi.fn();

function open(strict = false) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const Wrapper = strict ? StrictMode : Fragment;
  return render(
    <Wrapper>
      <QueryClientProvider client={client}>
        <ConfigProvider theme={{ token: { motion: false } }}>
          <AntdApp>
            <InviteByEmailModal open onClose={onClose} />
          </AntdApp>
        </ConfigProvider>
      </QueryClientProvider>
    </Wrapper>,
  );
}

const typeEmail = (value: string) =>
  fireEvent.change(screen.getByLabelText('Email'), { target: { value } });
const send = () => fireEvent.click(screen.getByText('Send invitation'));
const pickGroups = async (...names: string[]) => {
  fireEvent.mouseDown(screen.getByLabelText('Groups'));
  for (const name of names) fireEvent.click(await screen.findByTitle(name));
};

beforeEach(() => {
  createInvitation.mockReset().mockResolvedValue({});
  listRoles.mockReset().mockResolvedValue(roles);
  listAllGroups.mockReset().mockResolvedValue([group(1), group(2, true)]);
  onClose.mockReset();
  signInWith(['USER_MANAGE', 'GROUP_MANAGE']);
});

describe('InviteByEmailModal', () => {
  it('invites into the chosen groups and names the default ones', async () => {
    open();
    expect(await screen.findByText('Also joins the default groups: Team 2')).toBeInTheDocument();
    await screen.findByText('Analyst');
    typeEmail('new@example.com');
    await pickGroups('Team 1');
    send();
    await waitFor(() => expect(createInvitation).toHaveBeenCalled());
    expect(createInvitation.mock.calls[0]![0]).toEqual({
      email: 'new@example.com',
      display_name: null,
      role_id: 'r-analyst',
      group_ids: ['g-1'],
    });
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });

  it('sends no group_ids when none is chosen', async () => {
    open();
    await screen.findByText('Analyst');
    typeEmail('new@example.com');
    send();
    await waitFor(() => expect(createInvitation).toHaveBeenCalled());
    expect(createInvitation.mock.calls[0]![0]).not.toHaveProperty('group_ids');
  });

  it('hides the groups without GROUP_MANAGE, and inviting still works', async () => {
    signInWith(['USER_MANAGE']);
    open();
    await screen.findByText('Analyst');
    expect(screen.queryByLabelText('Groups')).toBeNull();
    expect(listAllGroups).not.toHaveBeenCalled();
    typeEmail('new@example.com');
    send();
    await waitFor(() => expect(onClose).toHaveBeenCalled());
  });

  it('refuses more groups than the server takes', async () => {
    const many = Array.from({ length: 21 }, (_, i) => group(i));
    listAllGroups.mockResolvedValue(many);
    open();
    await screen.findByText('Analyst');
    typeEmail('new@example.com');
    fireEvent.mouseDown(screen.getByLabelText('Groups'));
    await screen.findByTitle('Team 0');
    // The list is virtual, so pick by search instead of scrolling.
    for (const { name } of many) {
      fireEvent.change(screen.getByLabelText('Groups'), { target: { value: name } });
      fireEvent.click(
        document.querySelector(`.ant-select-item-option[title="${name}"]`) as Element,
      );
    }
    send();
    expect(await screen.findByText('Choose at most 20 groups.')).toBeInTheDocument();
    expect(createInvitation).not.toHaveBeenCalled();
  }, 20_000);

  it.each(['INVITATION_EMAIL_ALREADY_MEMBER', 'DUPLICATE_PENDING_INVITATION'])(
    'puts %s on the email field and stays open',
    async (error) => {
      createInvitation.mockRejectedValue(
        refusal(409, { error, title: 'Conflict', detail: 'That address is taken.' }),
      );
      open();
      await screen.findByText('Analyst');
      typeEmail('new@example.com');
      send();
      const text = await screen.findByText('That address is taken.');
      expect(text.closest('.ant-form-item')).toContainElement(screen.getByLabelText('Email'));
      expect(onClose).not.toHaveBeenCalled();
    },
  );

  it('cannot be closed while the answer is outstanding', async () => {
    createInvitation.mockReturnValue(new Promise(() => undefined));
    open();
    await screen.findByText('Analyst');
    typeEmail('new@example.com');
    send();
    await waitFor(() => expect(screen.getByText('Cancel').closest('button')).toBeDisabled());
    fireEvent.click(document.querySelector('.ant-modal-close')!);
    expect(onClose).not.toHaveBeenCalled();
  });

  it('preselects the role in strict mode too', async () => {
    open(true);
    expect(await screen.findByText('Analyst')).toBeInTheDocument();
  });

  it("shows the server's reason for any other refusal and stays open", async () => {
    createInvitation.mockRejectedValue(
      refusal(403, {
        error: 'INVITATION_GROUPS_FORBIDDEN',
        title: 'Forbidden',
        detail: 'You cannot assign groups.',
      }),
    );
    open();
    await screen.findByText('Analyst');
    typeEmail('new@example.com');
    send();
    expect(await screen.findByText('You cannot assign groups.')).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('has words for a group list that fails without a reason', async () => {
    listAllGroups.mockRejectedValue(Object.assign(refusal(500, {}), { message: '' }));
    open();
    expect(
      await screen.findByText(/could not be loaded.*Could not complete the request/),
    ).toBeInTheDocument();
  });

  it('says why the groups are missing, and can still invite', async () => {
    listAllGroups.mockRejectedValue(refusal(500, { detail: 'Database is down.' }));
    open();
    expect(await screen.findByText(/could not be loaded.*Database is down\./)).toBeInTheDocument();
    typeEmail('new@example.com');
    send();
    await waitFor(() => expect(createInvitation).toHaveBeenCalled());
  });

  it('keeps what was typed when the roles arrive late', async () => {
    let arrive: (value: RoleSummary[]) => void = () => undefined;
    listRoles.mockReturnValue(
      new Promise<RoleSummary[]>((resolve) => {
        arrive = resolve;
      }),
    );
    open();
    typeEmail('typed@example.com');
    await act(async () => arrive(roles));
    await screen.findByText('Analyst');
    expect(screen.getByLabelText('Email')).toHaveValue('typed@example.com');
  });

  it('requires a valid email', async () => {
    open();
    await screen.findByText('Analyst');
    typeEmail('nope');
    send();
    expect(await screen.findByText('Enter a valid email address.')).toBeInTheDocument();
    expect(createInvitation).not.toHaveBeenCalled();
  });
});
