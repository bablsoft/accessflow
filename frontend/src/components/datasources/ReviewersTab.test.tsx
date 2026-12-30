import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { DatasourceReviewer } from '@/types/api';
import type { AuthUser } from '@/api/auth';
import type { Permission } from '@/utils/permissions';

const listReviewers = vi.fn();
const addReviewer = vi.fn();
const removeReviewer = vi.fn();
const listUsers = vi.fn();
const listAllGroups = vi.fn();

vi.mock('@/api/datasourceReviewers', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/datasourceReviewers')>()),
  listReviewers: (...args: unknown[]) => listReviewers(...args),
  addReviewer: (...args: unknown[]) => addReviewer(...args),
  removeReviewer: (...args: unknown[]) => removeReviewer(...args),
}));

vi.mock('@/api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/admin')>()),
  listUsers: (...args: unknown[]) => listUsers(...args),
}));

vi.mock('@/api/groups', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/groups')>()),
  listAllGroups: (...args: unknown[]) => listAllGroups(...args),
}));

const { ReviewersTab } = await import('./ReviewersTab');

const userReviewer: DatasourceReviewer = {
  id: 'rev-1',
  datasource_id: 'ds-1',
  user_id: 'u-1',
  user_email: 'alice@example.com',
  user_display_name: 'Alice Engineer',
  group_id: null,
  group_name: null,
  created_by: 'u-9',
  created_at: '2026-09-01T10:00:00Z',
};

// The API omits null fields, so a group row carries no user_* keys at all.
const groupReviewer = {
  id: 'rev-2',
  datasource_id: 'ds-1',
  group_id: 'g-1',
  group_name: 'Billing Reviewers',
  created_by: 'u-9',
  created_at: '2026-09-02T10:00:00Z',
} as DatasourceReviewer;

const EMPTY_TEXT = 'No assigned reviewers';

function person(id: string, name: string, active = true) {
  return {
    id,
    email: `${name.toLowerCase()}@example.com`,
    display_name: name,
    active,
    principal_type: 'HUMAN',
  };
}

function serverError(status: number, detail: string) {
  return Object.assign(new Error('failed'), {
    isAxiosError: true,
    response: { status, data: { detail } },
  });
}

function signIn(permissions: Permission[]) {
  useAuthStore.setState({ user: { id: 'u-9', permissions } as unknown as AuthUser });
}

function renderTab({ hasReviewPlan = true } = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <AntdApp>
          <ReviewersTab dsId="ds-1" hasReviewPlan={hasReviewPlan} />
        </AntdApp>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { invalidate };
}

async function openAddModal(): Promise<HTMLElement> {
  fireEvent.click(await screen.findByText('Add reviewer'));
  return waitFor(() => {
    const el = document.querySelector<HTMLElement>('.ant-modal');
    expect(el).toBeTruthy();
    return el!;
  });
}

/** AntD's leave motion never ends in jsdom, so a closing dialog stays mounted: ask for its state. */
function isOpen(modal: HTMLElement): boolean {
  return modal.isConnected && !/-leave/.test(modal.className);
}

function optionLabels(): string[] {
  return [...document.querySelectorAll('.ant-select-item-option')].map(
    (el) => el.textContent ?? '',
  );
}

/** By id: "User" and "Group" also name the two halves of the target switch. */
async function pick(modal: HTMLElement, field: 'user_id' | 'group_id', option: string) {
  const input = await waitFor(() => {
    const el = modal.querySelector(`#datasource-reviewer_${field}`);
    expect(el).toBeTruthy();
    return el!;
  });
  fireEvent.mouseDown(input);
  const match = await waitFor(() => {
    const el = [...document.querySelectorAll('.ant-select-item-option')].find((o) =>
      o.textContent?.includes(option),
    );
    expect(el).toBeTruthy();
    return el!;
  });
  fireEvent.click(match);
}

describe('ReviewersTab', () => {
  beforeEach(() => {
    listReviewers.mockReset().mockResolvedValue([userReviewer, groupReviewer]);
    addReviewer.mockReset().mockResolvedValue(userReviewer);
    removeReviewer.mockReset().mockResolvedValue(undefined);
    listUsers.mockReset().mockResolvedValue({
      content: [person('u-1', 'Alice'), person('u-2', 'Bob'), person('u-3', 'Carol', false)],
      page: 0,
      size: 100,
      total_elements: 3,
      total_pages: 1,
    });
    listAllGroups.mockReset().mockResolvedValue([
      { id: 'g-1', name: 'Billing Reviewers' },
      { id: 'g-2', name: 'Finance' },
    ]);
    signIn(['DATASOURCE_PERMISSION_MANAGE', 'GROUP_MANAGE']);
  });

  it('lists the assigned users and groups', async () => {
    renderTab();

    expect(await screen.findByText('Alice Engineer')).toBeInTheDocument();
    expect(screen.getByText('alice@example.com')).toBeInTheDocument();
    expect(screen.getByText('Billing Reviewers').closest('a')).toHaveAttribute(
      'href',
      '/admin/groups/g-1',
    );
    expect(listReviewers).toHaveBeenCalledWith('ds-1');
  });

  it('shows the group as plain text to someone who cannot open it', async () => {
    signIn(['DATASOURCE_PERMISSION_MANAGE']);
    renderTab();

    expect((await screen.findByText('Billing Reviewers')).closest('a')).toBeNull();
  });

  it('explains that the review plan applies when nobody is assigned', async () => {
    listReviewers.mockResolvedValue([]);
    renderTab();

    expect(await screen.findByText(EMPTY_TEXT)).toBeInTheDocument();
    expect(screen.getByText(/^Every approver in the review plan can review/)).toBeInTheDocument();
    expect(screen.getByText(/attestation items/)).toBeInTheDocument();
    expect(screen.queryByText('This datasource has no review plan')).toBeNull();
  });

  it('does not claim to limit query review when the datasource has no review plan', async () => {
    listReviewers.mockResolvedValue([]);
    renderTab({ hasReviewPlan: false });

    expect(await screen.findByText(/^Only administrators can approve/)).toBeInTheDocument();
    expect(screen.getByText('This datasource has no review plan')).toBeInTheDocument();
    expect(screen.getByText(/attestation items/)).toBeInTheDocument();
    expect(screen.queryByText(/only they can approve queries/)).toBeNull();
    expect(screen.queryByText(/^Every approver in the review plan/)).toBeNull();

    const modal = await openAddModal();
    expect(within(modal).queryByText(/must also be an approver/)).toBeNull();
  });

  it('says that removing a reviewer changes nothing for queries without a review plan', async () => {
    listReviewers.mockResolvedValue([groupReviewer]);
    renderTab({ hasReviewPlan: false });
    await screen.findByText('Billing Reviewers');
    fireEvent.click(screen.getByLabelText('Remove Billing Reviewers'));

    expect(await screen.findByText(/^This does not change who approves/)).toBeInTheDocument();
    expect(screen.queryByText(/This is the last assigned reviewer/)).toBeNull();
  });

  it('shows a failed load with the server detail, never as an empty list', async () => {
    listReviewers.mockRejectedValueOnce(serverError(500, 'The server sentence.'));
    renderTab();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Failed to load the reviewers');
    expect(alert).toHaveTextContent('The server sentence.');
    expect(screen.queryByText(EMPTY_TEXT)).toBeNull();
    expect(screen.queryByText('Add reviewer')).toBeNull();

    fireEvent.click(within(alert).getByText('Retry'));
    expect(await screen.findByText('Alice Engineer')).toBeInTheDocument();
  });

  it('adds a user, offering only active people who are not assigned yet', async () => {
    const { invalidate } = renderTab();
    await screen.findByText('Alice Engineer');
    const modal = await openAddModal();
    await waitFor(() => expect(listUsers).toHaveBeenCalled());

    await pick(modal, 'user_id', 'Bob');
    expect(optionLabels().filter((label) => /alice|carol/i.test(label))).toEqual([]);
    fireEvent.click(within(modal).getByText('Add'));

    await waitFor(() => expect(addReviewer).toHaveBeenCalledWith('ds-1', { userId: 'u-2' }));
    expect(await screen.findByText('Reviewer added')).toBeInTheDocument();
    await waitFor(() => expect(isOpen(modal)).toBe(false));
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['datasourceReviewers', 'list', 'ds-1'] });
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['reviews'] });
  });

  it('adds a group, offering only groups that are not assigned yet', async () => {
    renderTab();
    await screen.findByText('Alice Engineer');
    const modal = await openAddModal();
    fireEvent.click(within(modal).getByText('Group'));

    await pick(modal, 'group_id', 'Finance');
    expect(optionLabels()).not.toContain('Billing Reviewers');
    fireEvent.click(within(modal).getByText('Add'));

    await waitFor(() => expect(addReviewer).toHaveBeenCalledWith('ds-1', { groupId: 'g-2' }));
  });

  it('requires a choice before it sends anything', async () => {
    renderTab();
    const modal = await openAddModal();
    fireEvent.click(within(modal).getByText('Add'));

    expect(await within(modal).findByText('Pick a user.')).toBeInTheDocument();
    expect(addReviewer).not.toHaveBeenCalled();
  });

  it('keeps the dialog open and shows the server detail when adding fails', async () => {
    addReviewer.mockRejectedValue(serverError(409, 'That user is already a reviewer.'));
    const { invalidate } = renderTab();
    const modal = await openAddModal();
    await pick(modal, 'user_id', 'Bob');
    fireEvent.click(within(modal).getByText('Add'));

    expect(await screen.findByText('That user is already a reviewer.')).toBeInTheDocument();
    expect(isOpen(modal)).toBe(true);
    // Somebody else added them first, so the list on screen is out of date.
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['datasourceReviewers', 'list', 'ds-1'] });
  });

  it('says so when the people to choose from cannot be loaded', async () => {
    listUsers.mockRejectedValue(serverError(403, 'Not allowed to list users.'));
    renderTab();
    const modal = await openAddModal();

    const alert = await within(modal).findByRole('alert');
    expect(alert).toHaveTextContent('Failed to load users');
    expect(alert).toHaveTextContent('Not allowed to list users.');
  });

  it('says so when the groups to choose from cannot be loaded', async () => {
    listAllGroups.mockRejectedValue(serverError(403, 'Not allowed to list groups.'));
    renderTab();
    const modal = await openAddModal();
    fireEvent.click(within(modal).getByText('Group'));

    const alert = await within(modal).findByRole('alert');
    expect(alert).toHaveTextContent('Failed to load groups');
    expect(alert).toHaveTextContent('Not allowed to list groups.');
  });

  it('removes a reviewer after confirmation', async () => {
    renderTab();
    await screen.findByText('Alice Engineer');
    fireEvent.click(screen.getByLabelText('Remove Alice Engineer'));

    expect(
      (await screen.findAllByText('Remove Alice Engineer from the reviewers?')).length,
    ).toBeGreaterThan(0);
    expect(screen.getByText(/only by the remaining reviewers/)).toBeInTheDocument();
    expect(removeReviewer).not.toHaveBeenCalled();
    fireEvent.click(screen.getByText('Remove'));

    await waitFor(() => expect(removeReviewer).toHaveBeenCalledWith('ds-1', 'rev-1'));
    expect(await screen.findByText('Reviewer removed')).toBeInTheDocument();
  });

  it('warns that removing the last reviewer opens review to the whole plan', async () => {
    listReviewers.mockResolvedValue([groupReviewer]);
    renderTab();
    await screen.findByText('Billing Reviewers');
    fireEvent.click(screen.getByLabelText('Remove Billing Reviewers'));

    expect(await screen.findByText(/This is the last assigned reviewer/)).toBeInTheDocument();
  });

  it('shows the server detail when removing fails', async () => {
    removeReviewer.mockRejectedValue(serverError(404, 'Reviewer assignment not found.'));
    renderTab();
    await screen.findByText('Alice Engineer');
    fireEvent.click(screen.getByLabelText('Remove Alice Engineer'));
    fireEvent.click(await screen.findByText('Remove'));

    expect(await screen.findByText('Reviewer assignment not found.')).toBeInTheDocument();
  });
});
