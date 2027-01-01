import { useState } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp, ConfigProvider } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { InvitationStatus, UserInvitation } from '@/types/api';

const { listInvitations, resendInvitation, revokeInvitation, bulkInvitationAction } = vi.hoisted(
  () => ({
    listInvitations: vi.fn(),
    resendInvitation: vi.fn(),
    revokeInvitation: vi.fn(),
    bulkInvitationAction: vi.fn(),
  }),
);
vi.mock('@/api/admin', async () => ({
  ...(await vi.importActual<typeof import('@/api/admin')>('@/api/admin')),
  listInvitations,
  resendInvitation,
  revokeInvitation,
  bulkInvitationAction,
}));

const { InvitationsTab } = await import('./InvitationsTab');
const { useInvitationBulkAction } = await import('./useInvitationBulkAction');

/** As in UsersPage: the bulk action outlives the tab. */
function Host() {
  const bulk = useInvitationBulkAction();
  const [shown, setShown] = useState(true);
  return (
    <>
      <button onClick={() => setShown(!shown)}>switch tab</button>
      {shown && <InvitationsTab onInvite={onInvite} onInviteMany={onInviteMany} bulk={bulk} />}
    </>
  );
}

function invitation(name: string, status: InvitationStatus = 'PENDING'): UserInvitation {
  return {
    id: `inv-${name}`,
    organization_id: 'org-1',
    email: `${name}@example.com`,
    display_name: null,
    role: 'ANALYST',
    role_id: 'r-1',
    role_name: 'ANALYST',
    status,
    groups: [],
    expires_at: '2026-06-01T00:00:00Z',
    accepted_at: null,
    revoked_at: null,
    invited_by_user_id: 'u-1',
    created_at: '2026-05-25T00:00:00Z',
  };
}

const pageOf = (content: UserInvitation[], total = content.length) => ({
  content,
  page: 0,
  size: 20,
  total_elements: total,
  total_pages: Math.ceil(total / 20),
});

function refusal(status: number, data: unknown): AxiosError {
  const response = { data, status, statusText: '', headers: {}, config: {} as never };
  return new AxiosError('failed', undefined, undefined, undefined, response as AxiosResponse);
}

function Url() {
  return <output data-testid="url">{useLocation().search}</output>;
}

const onInvite = vi.fn();
const onInviteMany = vi.fn();

function open(search = '') {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[`/admin/users${search}`]}>
        <ConfigProvider theme={{ token: { motion: false } }}>
          <AntdApp>
            <Host />
            <Url />
          </AntdApp>
        </ConfigProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const rowOf = async (name: string) =>
  (await screen.findByText(`${name}@example.com`)).closest('tr')!;
const select = async (...names: string[]) => {
  for (const name of names) {
    await screen.findByText(`${name}@example.com`);
    fireEvent.click(screen.getByLabelText(`Select ${name}@example.com`));
  }
};
const openMenu = async (name: string) => {
  await screen.findByText(`${name}@example.com`);
  fireEvent.click(screen.getByLabelText(`Actions for ${name}@example.com`));
};
const dialogTitle = (title: string) =>
  screen.queryByText(title, { selector: '.ant-modal-confirm-title' });
const confirmDialog = async (title: string) => {
  await waitFor(() => expect(dialogTitle(title)).not.toBeNull());
  fireEvent.click(document.querySelector('.ant-modal-confirm-btns .ant-btn-dangerous')!);
};

beforeEach(() => {
  listInvitations.mockReset().mockResolvedValue(pageOf([invitation('ann'), invitation('bob')]));
  resendInvitation.mockReset().mockResolvedValue(invitation('ann'));
  revokeInvitation.mockReset().mockResolvedValue(undefined);
  bulkInvitationAction.mockReset();
  onInvite.mockReset();
  onInviteMany.mockReset();
});

describe('InvitationsTab — list', () => {
  it('shows each status by its own name, with the groups', async () => {
    listInvitations.mockResolvedValue(
      pageOf([
        {
          ...invitation('ann'),
          groups: [
            { id: 'g-1', name: 'Analysts' },
            { id: 'g-2', name: 'Support' },
          ],
        },
        invitation('bob', 'EXPIRED'),
        invitation('cat', 'ACCEPTED'),
        invitation('dan', 'REVOKED'),
      ]),
    );
    open();
    expect(within(await rowOf('ann')).getByText('Pending')).toBeInTheDocument();
    expect(within(await rowOf('ann')).getByText('Analysts, Support')).toBeInTheDocument();
    expect(within(await rowOf('bob')).getByText('Expired')).toBeInTheDocument();
    expect(within(await rowOf('cat')).getByText('Accepted')).toBeInTheDocument();
    expect(within(await rowOf('dan')).getByText('Revoked')).toBeInTheDocument();
    expect(screen.getByText('Invitations: 4')).toBeInTheDocument();
  });

  it('reads the filters from the URL and leaves the order to the server', async () => {
    open('?tab=invitations&status=EXPIRED&q=ann&page=1');
    await waitFor(() => expect(listInvitations).toHaveBeenCalled());
    expect(listInvitations.mock.calls[0]![0]).toEqual({
      page: 1,
      size: 20,
      status: 'EXPIRED',
      q: 'ann',
    });
  });

  it('filters by status on the server, from the first page, and keeps the tab', async () => {
    listInvitations.mockResolvedValue(pageOf([invitation('ann')], 60));
    open('?tab=invitations&page=2');
    await screen.findByText('ann@example.com');
    fireEvent.mouseDown(screen.getByLabelText('Filter by status'));
    fireEvent.click(await screen.findByTitle('Expired'));
    await waitFor(() =>
      expect(listInvitations.mock.lastCall![0]).toEqual({ page: 0, size: 20, status: 'EXPIRED' }),
    );
    expect(screen.getByTestId('url')).toHaveTextContent('?tab=invitations&status=EXPIRED');
  });

  it('pages on the server, drops the selection and never claims an empty list', async () => {
    listInvitations.mockResolvedValueOnce(pageOf([invitation('ann')], 45));
    open('?tab=invitations');
    await select('ann');
    let answer: (value: unknown) => void = () => undefined;
    listInvitations.mockReturnValueOnce(
      new Promise((resolve) => {
        answer = resolve;
      }),
    );
    fireEvent.click(document.querySelector('.ant-pagination-item-2 a, .ant-pagination-item-2 button')!);
    await waitFor(() =>
      expect(listInvitations.mock.lastCall![0]).toEqual({ page: 1, size: 20 }),
    );
    expect(screen.queryByText('Selected: 1')).toBeNull();
    expect(screen.queryByText('No matches')).toBeNull();
    await act(async () => answer({ ...pageOf([invitation('zoe')], 45), page: 1 }));
    expect(await screen.findByText('zoe@example.com')).toBeInTheDocument();
    expect(screen.queryByText('ann@example.com')).toBeNull();
    expect(screen.getByTestId('url')).toHaveTextContent('?tab=invitations&page=1');
  });

  it('searches by email on the server', async () => {
    open();
    await screen.findByText('ann@example.com');
    const box = screen.getByLabelText('Search email…');
    fireEvent.change(box, { target: { value: 'ann' } });
    fireEvent.keyDown(box, { key: 'Enter', code: 'Enter' });
    await waitFor(() => expect(listInvitations.mock.lastCall![0]).toMatchObject({ q: 'ann' }));
  });

  it('offers to invite someone while there are no invitations', async () => {
    listInvitations.mockResolvedValue(pageOf([]));
    open();
    await screen.findByText('No invitations yet');
    fireEvent.click(screen.getByText('Invite via email'));
    expect(onInvite).toHaveBeenCalledTimes(1);
    fireEvent.click(screen.getByText('Invite several people'));
    expect(onInviteMany).toHaveBeenCalledTimes(1);
  });

  it('says so when only the filter matches nothing', async () => {
    listInvitations.mockResolvedValue(pageOf([]));
    open('?status=REVOKED');
    expect(
      await screen.findByText('No matches'),
    ).toBeInTheDocument();
    expect(screen.queryByText('No invitations yet')).toBeNull();
  });

  it('clears every filter when they match nothing, and keeps the tab', async () => {
    listInvitations.mockImplementation((filters: { q?: string; status?: string }) =>
      Promise.resolve(pageOf(filters.q || filters.status ? [] : [invitation('ann')])),
    );
    open('?tab=invitations&status=REVOKED&q=zoe');
    await screen.findByText('No matches');
    expect(screen.getByLabelText('Search email…')).toHaveValue('zoe');
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(await screen.findByText('ann@example.com')).toBeInTheDocument();
    expect(listInvitations.mock.lastCall![0]).toEqual({ page: 0, size: 20 });
    expect(screen.getByLabelText('Search email…')).toHaveValue('');
    expect(screen.getByTestId('url').textContent).toBe('?tab=invitations');
  });

  it('shows a failed read with its reason, never an empty list', async () => {
    listInvitations.mockRejectedValueOnce(refusal(500, { detail: 'Database is down.' }));
    open();
    const alert = await screen.findByTestId('invitations-load-error');
    expect(alert).toHaveTextContent('Database is down.');
    expect(screen.queryByText('No invitations yet')).toBeNull();
    fireEvent.click(within(alert).getByText('Retry'));
    expect(await screen.findByText('ann@example.com')).toBeInTheDocument();
  });
});

describe('InvitationsTab — one invitation', () => {
  it('resends from the row menu', async () => {
    open();
    await openMenu('ann');
    fireEvent.click(await screen.findByText('Resend'));
    expect(await screen.findByText('Invitation resent')).toBeInTheDocument();
    expect(resendInvitation).toHaveBeenCalledWith('inv-ann');
    await waitFor(() => expect(listInvitations).toHaveBeenCalledTimes(2));
  });

  it("shows the server's reason when a resend is refused", async () => {
    resendInvitation.mockRejectedValue(
      refusal(422, { title: 'Unprocessable Content', detail: 'Set up email first.' }),
    );
    open();
    await openMenu('ann');
    fireEvent.click(await screen.findByText('Resend'));
    expect(await screen.findByText('Set up email first.')).toBeInTheDocument();
  });

  it('revokes only after the confirmation, and closes the dialog when it fails', async () => {
    revokeInvitation.mockRejectedValue(refusal(404, { detail: 'Gone already.' }));
    open();
    await openMenu('ann');
    fireEvent.click(await screen.findByText('Revoke'));
    await waitFor(() => expect(dialogTitle('Revoke this invitation?')).not.toBeNull());
    expect(revokeInvitation).not.toHaveBeenCalled();
    await confirmDialog('Revoke this invitation?');
    expect(await screen.findByText('Gone already.')).toBeInTheDocument();
    expect(revokeInvitation).toHaveBeenCalledWith('inv-ann');
    await waitFor(() => expect(dialogTitle('Revoke this invitation?')).toBeNull());
  });
});

describe('InvitationsTab — several invitations', () => {
  it('lets only pending and expired rows be selected', async () => {
    listInvitations.mockResolvedValue(
      pageOf([
        invitation('ann'),
        invitation('bob', 'EXPIRED'),
        invitation('cat', 'ACCEPTED'),
        invitation('dan', 'REVOKED'),
      ]),
    );
    open();
    await screen.findByText('ann@example.com');
    expect(screen.getByLabelText('Select ann@example.com')).toBeEnabled();
    expect(screen.getByLabelText('Select bob@example.com')).toBeEnabled();
    expect(screen.getByLabelText('Select cat@example.com')).toBeDisabled();
    expect(screen.getByLabelText('Select dan@example.com')).toBeDisabled();
  });

  it('resends the selected ones and clears the selection', async () => {
    bulkInvitationAction.mockResolvedValue([
      { invitation_id: 'inv-ann', status: 'SUCCESS' },
      { invitation_id: 'inv-bob', status: 'SUCCESS' },
    ]);
    open();
    await select('ann', 'bob');
    expect(screen.getByText('Selected: 2')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Resend selected'));
    expect(await screen.findByText('Invitations resent: 2')).toBeInTheDocument();
    expect(bulkInvitationAction).toHaveBeenCalledWith({
      invitation_ids: ['inv-ann', 'inv-bob'],
      action: 'RESEND',
    });
    await waitFor(() => expect(screen.queryByText('Resend selected')).toBeNull());
    expect(screen.queryByTestId('invitations-bulk-outcome')).toBeNull();
  });

  it('names each skipped invitation and its reason, and keeps it selected', async () => {
    bulkInvitationAction.mockResolvedValue([
      { invitation_id: 'inv-ann', status: 'SUCCESS' },
      {
        invitation_id: 'inv-bob',
        status: 'INVALID_STATE',
        error_code: 'INVITATION_ALREADY_ACCEPTED',
        error: 'Already accepted.',
      },
    ]);
    open();
    await select('ann', 'bob');
    fireEvent.click(screen.getByText('Revoke selected'));
    expect(await screen.findByText(/^Selected: 2\. Their invitation links/)).toBeInTheDocument();
    await confirmDialog('Revoke the selected invitations?');

    const outcome = await screen.findByTestId('invitations-bulk-outcome');
    expect(outcome).toHaveTextContent('Revoked: 1 · Failed: 1');
    expect(outcome).toHaveTextContent('bob@example.com — Already accepted.');
    expect(outcome).not.toHaveTextContent('ann@example.com');
    expect(bulkInvitationAction).toHaveBeenCalledWith({
      invitation_ids: ['inv-ann', 'inv-bob'],
      action: 'REVOKE',
    });
    expect(screen.getByText('Selected: 1')).toBeInTheDocument();

    fireEvent.click(within(outcome).getByLabelText('Close'));
    await waitFor(() => expect(screen.queryByTestId('invitations-bulk-outcome')).toBeNull());
  });

  it('still names a skipped invitation that the refreshed list no longer has', async () => {
    bulkInvitationAction.mockResolvedValue([
      { invitation_id: 'inv-bob', status: 'NOT_FOUND', error: 'Not found.' },
    ]);
    open();
    await select('bob');
    listInvitations.mockResolvedValue(pageOf([invitation('ann')]));
    fireEvent.click(screen.getByText('Resend selected'));
    expect(await screen.findByTestId('invitations-bulk-outcome')).toHaveTextContent(
      'bob@example.com — Not found.',
    );
    await waitFor(() => expect(screen.getByText('Invitations: 1')).toBeInTheDocument());
    expect(screen.queryByText('Selected: 1')).toBeNull();
    expect(screen.getByTestId('invitations-bulk-outcome')).toHaveTextContent('bob@example.com');
  });

  it('does not invite a second resend after a timeout, which may have gone through', async () => {
    bulkInvitationAction.mockRejectedValue(refusal(504, { detail: 'Gateway timeout.' }));
    open();
    await select('ann');
    fireEvent.click(screen.getByText('Resend selected'));
    expect(await screen.findByText(/Check the new expiry dates/)).toBeInTheDocument();
    await waitFor(() => expect(listInvitations).toHaveBeenCalledTimes(2));
    expect(screen.queryByText('Selected: 1')).toBeNull();
  });

  it("shows the server's reason and keeps the selection when nothing was sent", async () => {
    bulkInvitationAction.mockRejectedValue(refusal(422, { detail: 'Set up email first.' }));
    open();
    await select('ann');
    fireEvent.click(screen.getByText('Resend selected'));
    expect(await screen.findByText('Set up email first.')).toBeInTheDocument();
    await waitFor(() => expect(listInvitations).toHaveBeenCalledTimes(2));
    expect(screen.getByText('Selected: 1')).toBeInTheDocument();
  });

  it('stays locked and keeps the failures when the tab is left meanwhile', async () => {
    let answer: (value: unknown) => void = () => undefined;
    bulkInvitationAction.mockReturnValue(
      new Promise((resolve) => {
        answer = resolve;
      }),
    );
    open();
    await select('ann');
    fireEvent.click(screen.getByText('Resend selected'));
    await waitFor(() => expect(bulkInvitationAction).toHaveBeenCalled());
    fireEvent.click(screen.getByText('switch tab'));
    expect(screen.queryByText('ann@example.com')).toBeNull();

    fireEvent.click(screen.getByText('switch tab'));
    await screen.findByText('ann@example.com');
    expect(screen.getByLabelText('Select ann@example.com')).toBeDisabled();

    fireEvent.click(screen.getByText('switch tab'));
    await act(async () =>
      answer([{ invitation_id: 'inv-ann', status: 'FAILED', error: 'Mail is down.' }]),
    );
    expect(await screen.findByText('Resent: 0 · Failed: 1')).toBeInTheDocument();
    fireEvent.click(screen.getByText('switch tab'));
    expect(await screen.findByTestId('invitations-bulk-outcome')).toHaveTextContent(
      'ann@example.com — Mail is down.',
    );
  });

  it('drops the selection when the filter changes or is cleared by hand', async () => {
    open();
    await select('ann');
    fireEvent.click(screen.getByText('Clear selection'));
    expect(screen.queryByText('Selected: 1')).toBeNull();

    await select('ann');
    fireEvent.mouseDown(screen.getByLabelText('Filter by status'));
    fireEvent.click(await screen.findByTitle('Pending'));
    await waitFor(() => expect(listInvitations).toHaveBeenCalledTimes(2));
    await screen.findByText('ann@example.com');
    expect(screen.queryByText('Selected: 1')).toBeNull();
  });
});
