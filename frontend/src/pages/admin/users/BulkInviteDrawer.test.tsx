import { Fragment, StrictMode, useState } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntdApp, ConfigProvider } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import { invitationKeys } from '@/api/admin';
import { useAuthStore } from '@/store/authStore';
import type { RoleSummary, UserGroup } from '@/types/api';

const { bulkInvite, listRoles, listAllGroups, downloadBlob } = vi.hoisted(() => ({
  bulkInvite: vi.fn(),
  listRoles: vi.fn(),
  listAllGroups: vi.fn(),
  downloadBlob: vi.fn(),
}));
vi.mock('@/api/admin', async () => ({
  ...(await vi.importActual<typeof import('@/api/admin')>('@/api/admin')),
  bulkInvite,
}));
vi.mock('@/api/roles', async () => ({
  ...(await vi.importActual<typeof import('@/api/roles')>('@/api/roles')),
  listRoles,
}));
vi.mock('@/api/groups', async () => ({
  ...(await vi.importActual<typeof import('@/api/groups')>('@/api/groups')),
  listAllGroups,
}));
vi.mock('@/utils/downloadBlob', () => ({ downloadBlob }));

const { BulkInviteDrawer } = await import('./BulkInviteDrawer');

const at = '2026-01-01T00:00:00Z';
const role = (id: string, name: string, system = true): RoleSummary => ({
  id,
  organization_id: 'org-1',
  name,
  description: null,
  system,
  permissions: [],
  assigned_user_count: 0,
  created_at: at,
  updated_at: at,
});
const group = (id: string, name: string): UserGroup => ({
  id,
  organization_id: 'org-1',
  name,
  description: null,
  member_count: 0,
  default_for_new_users: false,
  created_at: at,
  updated_at: at,
});

function refusal(status: number, data: unknown): AxiosError {
  const response = { data, status, statusText: '', headers: {}, config: {} as never };
  return new AxiosError('failed', undefined, undefined, undefined, response as AxiosResponse);
}

function signInWith(...permissions: string[]) {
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
let client: QueryClient;

function Host() {
  const [open, setOpen] = useState(true);
  return (
    <>
      <button onClick={() => setOpen(true)}>reopen</button>
      <BulkInviteDrawer
        open={open}
        onClose={() => {
          onClose();
          setOpen(false);
        }}
      />
    </>
  );
}

function Url() {
  const { pathname, search } = useLocation();
  return <output data-testid="url">{pathname + search}</output>;
}

function open(strict = false) {
  client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const Wrapper = strict ? StrictMode : Fragment;
  return render(
    <Wrapper>
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/admin/users']}>
          <ConfigProvider theme={{ token: { motion: false } }}>
            <AntdApp>
              <Host />
              <Url />
            </AntdApp>
          </ConfigProvider>
        </MemoryRouter>
      </QueryClientProvider>
    </Wrapper>,
  );
}

const buttonOf = (text: string) => screen.getByText(text).closest('button')!;
const click = (text: string) => fireEvent.click(buttonOf(text));
const loaded = () => screen.findByText('Analyst');
const paste = async (text: string) => {
  await loaded();
  fireEvent.change(screen.getByLabelText('Emails'), { target: { value: text } });
};
const toPreview = async () => {
  await waitFor(() => expect(buttonOf('Continue')).toBeEnabled());
  click('Continue');
  await screen.findByText('Check the list');
};
const upload = (text: string, name = 'people.csv') => {
  const file = new File([text], name, { type: 'text/csv' });
  // jsdom has no Blob.text().
  file.text = () => Promise.resolve(text);
  fireEvent.change(document.querySelector('input[type="file"]')!, { target: { files: [file] } });
  return file;
};
const openCsv = async () => {
  await loaded();
  fireEvent.click(screen.getByText('Upload CSV'));
  await screen.findByText('Download template');
};
const rowOf = (email: string) => screen.getByText(email).closest('tr')!;
const emailsShown = () =>
  [...document.querySelectorAll('tbody tr.ant-table-row td:first-child')].map((td) => td.textContent);
const counts = () => screen.getByTestId('bulk-invite-counts').textContent;
const payload = () => bulkInvite.mock.lastCall![0];

beforeEach(() => {
  bulkInvite.mockReset().mockImplementation((input: { invitations: { email: string }[] }) =>
    Promise.resolve(input.invitations.map(({ email }) => ({ email, status: 'INVITED' }))),
  );
  listRoles
    .mockReset()
    .mockResolvedValue([role('r-admin', 'ADMIN'), role('r-analyst', 'ANALYST')]);
  listAllGroups.mockReset().mockResolvedValue([group('g-1', 'Billing'), group('g-2', 'Support')]);
  downloadBlob.mockReset();
  onClose.mockReset();
  signInWith('USER_MANAGE', 'GROUP_MANAGE', 'NOTIFICATION_CHANNEL_MANAGE', 'SMTP_CONFIGURE');
});

describe('BulkInviteDrawer — pasted list', () => {
  it('goes from the list over the preview to one result per row', async () => {
    open(true);
    await paste('Ann Lee <ann@x.io>\nnobody\nbob@x.io, ANN@x.io');
    await toPreview();
    expect(bulkInvite).not.toHaveBeenCalled();
    expect(counts()).toBe('Ready: 2With problems: 2');
    expect(rowOf('ann@x.io')).toHaveTextContent('Ann LeeAnalyst—Ready');
    expect(rowOf('nobody')).toHaveTextContent('This is not a valid email address.');
    expect(rowOf('ANN@x.io')).toHaveTextContent('This address is already in the list.');

    const invalidate = vi.spyOn(client, 'invalidateQueries');
    click('Send invitations');
    expect(await screen.findByText('Invited: 2 of 2')).toBeInTheDocument();
    expect(payload()).toEqual({
      role_id: 'r-analyst',
      invitations: [{ email: 'ann@x.io', display_name: 'Ann Lee' }, { email: 'bob@x.io' }],
    });
    expect(emailsShown()).toEqual(['ann@x.io', 'bob@x.io']);
    expect(invalidate).toHaveBeenCalledWith({ queryKey: invitationKeys.all });
  });

  it('asks for at least one address', async () => {
    open();
    await paste(' \n ');
    await waitFor(() => expect(buttonOf('Continue')).toBeEnabled());
    click('Continue');
    expect(await screen.findByText('Enter at least one email address.')).toBeInTheDocument();
    expect(screen.queryByText('Check the list')).toBeNull();
  });

  it('invites into the groups of the batch', async () => {
    open();
    await paste('ann@x.io');
    fireEvent.mouseDown(screen.getByLabelText('Groups'));
    fireEvent.click(await screen.findByTitle('Support'));
    await toPreview();
    expect(rowOf('ann@x.io')).toHaveTextContent('Support');
    click('Send invitations');
    await screen.findByText('Invited: 1 of 1');
    expect(payload()).toEqual({
      role_id: 'r-analyst',
      group_ids: ['g-2'],
      invitations: [{ email: 'ann@x.io' }],
    });
  });

  it('keeps the input on the way back, and sends nothing for a removed row', async () => {
    open();
    await paste('ann@x.io bob@x.io');
    await toPreview();
    click('Back');
    expect(await screen.findByLabelText('Emails')).toHaveValue('ann@x.io bob@x.io');
    await toPreview();
    fireEvent.click(screen.getByLabelText('Remove ann@x.io'));
    expect(counts()).toBe('Ready: 1With problems: 0');
    click('Send invitations');
    await screen.findByText('Invited: 1 of 1');
    expect(payload().invitations).toEqual([{ email: 'bob@x.io' }]);
  });

  it('does not bring a removed person back after a change of the role', async () => {
    open();
    await paste('ann@x.io bob@x.io');
    await toPreview();
    fireEvent.click(screen.getByLabelText('Remove ann@x.io'));
    click('Back');
    await screen.findByLabelText('Emails');
    fireEvent.mouseDown(screen.getByLabelText('Role'));
    fireEvent.click(await screen.findByTitle('Admin'));
    await toPreview();
    expect(counts()).toBe('Ready: 1With problems: 0');
    expect(rowOf('bob@x.io')).toHaveTextContent('Admin');

    click('Back');
    fireEvent.change(await screen.findByLabelText('Emails'), {
      target: { value: 'ann@x.io bob@x.io eve@x.io' },
    });
    await toPreview();
    expect(emailsShown()).toEqual(['ann@x.io', 'bob@x.io', 'eve@x.io']);
  });

  it('moves the focus to the step, and after a removal to the next row', async () => {
    open();
    await paste('ann@x.io bob@x.io eve@x.io');
    await toPreview();
    await waitFor(() => expect(screen.getByText('Check the list')).toHaveFocus());
    fireEvent.click(screen.getByLabelText('Remove bob@x.io'));
    await waitFor(() => expect(screen.getByLabelText('Remove eve@x.io')).toHaveFocus());
    fireEvent.click(screen.getByLabelText('Remove eve@x.io'));
    await waitFor(() => expect(screen.getByLabelText('Remove ann@x.io')).toHaveFocus());
    fireEvent.click(screen.getByLabelText('Remove ann@x.io'));
    await waitFor(() =>
      expect(document.activeElement).toContainElement(screen.getByTestId('bulk-invite-counts')),
    );
  });

  it('sends nothing when no row is ready', async () => {
    open();
    await paste('nobody');
    await toPreview();
    expect(buttonOf('Send invitations')).toBeDisabled();
    fireEvent.click(screen.getByLabelText('Remove nobody'));
    expect(screen.getByText('The list is empty. Go back to add people.')).toBeInTheDocument();
  });

  it('does not cut a list over the limit but waits until it is short enough', async () => {
    open();
    await paste(Array.from({ length: 101 }, (_v, i) => `u${i}@x.io`).join('\n'));
    await toPreview();
    expect(counts()).toBe('Ready: 101With problems: 0Over the limit: 1');
    expect(buttonOf('Send invitations')).toBeDisabled();
    fireEvent.click(screen.getByLabelText('Remove u0@x.io'));
    expect(counts()).toBe('Ready: 100With problems: 0');
    expect(buttonOf('Send invitations')).toBeEnabled();
  });

  it('offers no groups without GROUP_MANAGE', async () => {
    signInWith('USER_MANAGE');
    open();
    await loaded();
    expect(screen.queryByLabelText('Groups')).toBeNull();
    expect(listAllGroups).not.toHaveBeenCalled();
  });
});

describe('BulkInviteDrawer — CSV', () => {
  const csv = 'email,display_name,role,groups,team\nann@x.io,Ann,admin,Support,A\nbob@x.io,,,,B\n';

  it('lets a row override the batch and names the columns it ignores', async () => {
    open();
    await openCsv();
    upload(csv);
    expect(await screen.findByText('people.csv')).toBeInTheDocument();
    await toPreview();
    expect(screen.getByText('These columns are not used: team')).toBeInTheDocument();
    expect(rowOf('ann@x.io')).toHaveTextContent('AnnAdminSupportReady');
    click('Send invitations');
    await screen.findByText('Invited: 2 of 2');
    expect(payload()).toEqual({
      role_id: 'r-analyst',
      invitations: [
        { email: 'ann@x.io', display_name: 'Ann', role_id: 'r-admin', group_ids: ['g-2'] },
        { email: 'bob@x.io' },
      ],
    });
  });

  it('names unknown roles and groups', async () => {
    open();
    await openCsv();
    upload('email,role,groups\nann@x.io,Boss,\nbob@x.io,,Billing|Nope\n');
    await screen.findByText('people.csv');
    await toPreview();
    expect(rowOf('ann@x.io')).toHaveTextContent('There is no role with this name: Boss');
    expect(rowOf('bob@x.io')).toHaveTextContent('There is no group with this name: Nope');
  });

  it('refuses the groups of a file without GROUP_MANAGE', async () => {
    signInWith('USER_MANAGE');
    open();
    await openCsv();
    upload(csv);
    await screen.findByText('people.csv');
    await toPreview();
    expect(rowOf('ann@x.io')).toHaveTextContent('You need permission to manage groups');
    expect(rowOf('bob@x.io')).toHaveTextContent('Ready');
  });

  it('never calls a group unknown because the list did not load', async () => {
    listAllGroups.mockRejectedValueOnce(refusal(500, { detail: 'Database is down.' }));
    open();
    await openCsv();
    expect(await screen.findByText(/Database is down\./)).toBeInTheDocument();
    upload(csv);
    await screen.findByText('people.csv');
    click('Continue');
    expect(
      await screen.findByText(/the group list could not be loaded/),
    ).toBeInTheDocument();
    click('Retry');
    await waitFor(() => expect(screen.queryByText(/Database is down\./)).toBeNull());
    expect(screen.queryByText(/the group list could not be loaded/)).toBeNull();
    await toPreview();
    expect(counts()).toBe('Ready: 2With problems: 0');
  });

  it('asks for a file, and says what is wrong with one', async () => {
    open();
    await openCsv();
    await waitFor(() => expect(buttonOf('Continue')).toBeEnabled());
    click('Continue');
    expect(await screen.findByText('Choose a CSV file.')).toBeInTheDocument();

    upload('x', 'people.xlsx');
    expect(await screen.findByText('Choose a file that ends in .csv.')).toBeInTheDocument();
    upload('a'.repeat(1024 * 1024 + 1));
    expect(await screen.findByText('The file is larger than 1 MB.')).toBeInTheDocument();
    upload('name\nAnn');
    expect(
      await screen.findByText('The first line must name the columns, and one of them must be email.'),
    ).toBeInTheDocument();
    click('Continue');
    await waitFor(() => expect(screen.queryByText('Check the list')).toBeNull());
  });

  it('reports a file the browser cannot read', async () => {
    open();
    await openCsv();
    const file = new File(['email'], 'people.csv');
    file.text = () => Promise.reject(new DOMException('gone', 'NotReadableError'));
    fireEvent.change(document.querySelector('input[type="file"]')!, { target: { files: [file] } });
    expect(
      await screen.findByText('The file could not be read. Choose it again.'),
    ).toBeInTheDocument();
  });

  it('downloads a template', async () => {
    open();
    await openCsv();
    click('Download template');
    expect(downloadBlob.mock.calls[0]![0].filename).toBe('accessflow-invitations.csv');
  });
});

describe('BulkInviteDrawer — answer', () => {
  const answers = [
    { email: 'a@x.io', status: 'INVITED', invitation_id: 'i-1' },
    { email: 'b@x.io', status: 'ALREADY_MEMBER', error: 'Is a member.' },
    { email: 'c@x.io', status: 'ALREADY_INVITED', error: 'Was invited.' },
    { email: 'd@x.io', status: 'INVALID', error: 'Unknown role.' },
    { email: 'e@x.io', status: 'FAILED', error: 'Not delivered.' },
  ];
  const send = async () => {
    bulkInvite.mockResolvedValue(answers);
    open();
    await paste(answers.map((answer) => answer.email).join('\n'));
    await toPreview();
    click('Send invitations');
    await screen.findByText('Invited: 1 of 5');
  };

  it('shows what the server said about each row, and filters by it', async () => {
    await send();
    expect(rowOf('a@x.io')).toHaveTextContent('Invited—');
    expect(rowOf('b@x.io')).toHaveTextContent('Already a memberIs a member.');
    expect(rowOf('c@x.io')).toHaveTextContent('Already invitedWas invited.');
    expect(rowOf('d@x.io')).toHaveTextContent('InvalidUnknown role.');
    expect(rowOf('e@x.io')).toHaveTextContent('FailedNot delivered.');
    fireEvent.mouseDown(screen.getByLabelText('Filter by status'));
    fireEvent.click(await screen.findByTitle('Failed'));
    await waitFor(() => expect(emailsShown()).toEqual(['e@x.io']));
  });

  it('matches the answers by position', async () => {
    bulkInvite.mockResolvedValue([{ status: 'FAILED' }, { email: 'B@X.IO', status: 'INVITED' }]);
    open();
    await paste('a@x.io b@x.io');
    await toPreview();
    click('Send invitations');
    await screen.findByText('Invited: 1 of 2');
    expect(emailsShown()).toEqual(['a@x.io', 'b@x.io']);
    expect(rowOf('a@x.io')).toHaveTextContent('Failed');
  });

  it('copies the addresses that still need work', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', Object.create(navigator, { clipboard: { value: { writeText } } }));
    try {
      await send();
      click('Copy emails that failed');
      await waitFor(() => expect(writeText).toHaveBeenCalledWith('d@x.io\ne@x.io'));
      expect(await screen.findByText('Emails copied: 2')).toBeInTheDocument();
      writeText.mockRejectedValue(new Error('denied'));
      click('Copy emails that failed');
      expect(await screen.findByText(/could not be copied/)).toBeInTheDocument();
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('leads to the invitations, and starts over when opened again', async () => {
    await send();
    click('View invitations');
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('url')).toHaveTextContent('/admin/users?tab=invitations');
    fireEvent.click(screen.getByText('reopen'));
    expect(await screen.findByLabelText('Emails')).toHaveValue('');
    await waitFor(() => expect(buttonOf('Continue')).toBeEnabled());
  });
});

describe('BulkInviteDrawer — request failures', () => {
  const sendAnd = async (error: AxiosError) => {
    bulkInvite.mockRejectedValue(error);
    open();
    await paste('ann@x.io');
    await toPreview();
    await waitFor(() => expect(screen.getByText('Check the list')).toHaveFocus());
    click('Send invitations');
  };

  it('keeps the preview and links to the system email setup', async () => {
    await sendAnd(
      refusal(422, {
        error: 'SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE',
        detail: 'Set up email first.',
      }),
    );
    expect(await screen.findByText('Set up email first.')).toBeInTheDocument();
    const link = screen.getByText('Open the System SMTP settings (new tab)');
    expect(link).toHaveAttribute('href', '/admin/notifications');
    // The checked list would be lost in this tab.
    expect(link).toHaveAttribute('target', '_blank');
    expect(document.activeElement).toContainElement(link);
    expect(rowOf('ann@x.io')).toBeInTheDocument();
    expect(buttonOf('Send invitations')).toBeEnabled();
  });

  it.each([['NOTIFICATION_CHANNEL_MANAGE'], ['SMTP_CONFIGURE']])(
    'shows no link to an admin who only has %s',
    async (permission) => {
      signInWith('USER_MANAGE', permission);
      await sendAnd(
        refusal(422, { error: 'SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE', detail: 'Set up email.' }),
      );
      await screen.findByText('Set up email.');
      expect(screen.queryByText('Open the System SMTP settings (new tab)')).toBeNull();
    },
  );

  it('has words for a refusal without a reason', async () => {
    await sendAnd(Object.assign(refusal(409, {}), { message: '' }));
    expect(await screen.findByText('The invitations were not sent')).toBeInTheDocument();
    expect(screen.getByText('Could not complete the request. Please try again.')).toBeInTheDocument();
  });

  it('reads the invitations again, because a part may have been sent', async () => {
    bulkInvite.mockRejectedValue(new AxiosError('Network Error'));
    open();
    await paste('ann@x.io');
    await toPreview();
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    click('Send invitations');
    await screen.findByText(/You can safely send the list again/);
    expect(invalidate).toHaveBeenCalledWith({ queryKey: invitationKeys.all });
  });

  it('says that a part may have been sent when no answer came', async () => {
    await sendAnd(new AxiosError('Network Error'));
    expect(await screen.findByText(/You can safely send the list again/)).toBeInTheDocument();
    click('Back');
    await screen.findByLabelText('Emails');
    await toPreview();
    expect(screen.queryByText(/You can safely send the list again/)).toBeNull();
  });
});

describe('BulkInviteDrawer — closing', () => {
  const closeIcon = () => document.querySelector('.ant-drawer-close')!;

  it('asks before typed addresses are lost', async () => {
    open();
    await paste('ann@x.io');
    fireEvent.click(closeIcon());
    await waitFor(() =>
      expect(document.querySelector('.ant-modal-confirm-btns')).toBeInTheDocument(),
    );
    expect(onClose).not.toHaveBeenCalled();
    fireEvent.click(document.querySelector('.ant-modal-confirm-btns .ant-btn-dangerous')!);
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });

  it('closes at once when nothing was typed', async () => {
    open();
    await loaded();
    click('Cancel');
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('stays open while the batch is being sent', async () => {
    let answer: (value: unknown) => void = () => undefined;
    bulkInvite.mockReturnValue(
      new Promise((resolve) => {
        answer = resolve;
      }),
    );
    open();
    await paste('ann@x.io');
    await toPreview();
    click('Send invitations');
    await waitFor(() => expect(buttonOf('Back')).toBeDisabled());
    fireEvent.click(closeIcon());
    expect(onClose).not.toHaveBeenCalled();
    // Neither can the step indicator leave the list.
    const people = screen.getByText('People');
    expect(people.closest('button')).toBeNull();
    fireEvent.click(people);
    expect(screen.getByText('Check the list')).toBeInTheDocument();
    answer([{ email: 'ann@x.io', status: 'INVITED' }]);
    expect(await screen.findByText('Invited: 1 of 1')).toBeInTheDocument();
  });

  it('cannot continue while the roles are missing', async () => {
    listRoles.mockRejectedValueOnce(refusal(500, { detail: 'Roles are down.' }));
    open();
    expect(await screen.findByText('Roles are down.')).toBeInTheDocument();
    expect(buttonOf('Continue')).toBeDisabled();
    click('Retry');
    await loaded();
    await waitFor(() => expect(buttonOf('Continue')).toBeEnabled());
  });
});
