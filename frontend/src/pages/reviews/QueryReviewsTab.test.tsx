import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { ShortcutCheatSheet } from '@/shortcuts/ShortcutCheatSheet';
import { TourContext } from '@/components/tour/tourContext';
import { ShortcutProvider } from '@/shortcuts/ShortcutProvider';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { PendingReviewsPage, SavedView } from '@/types/api';
import { problemError } from '@/mocks/problemError';

const {
  listPendingReviewsMock,
  approveQueryMock,
  rejectQueryMock,
  bulkDecideReviewsMock,
} = vi.hoisted(() => ({
  listPendingReviewsMock: vi.fn(),
  approveQueryMock: vi.fn(),
  rejectQueryMock: vi.fn(),
  bulkDecideReviewsMock: vi.fn(),
}));

vi.mock('@/api/reviews', () => ({
  listPendingReviews: listPendingReviewsMock,
  approveQuery: approveQueryMock,
  rejectQuery: rejectQueryMock,
  bulkDecideReviews: bulkDecideReviewsMock,
  reviewKeys: {
    all: ['reviews'] as const,
    pending: () => ['reviews', 'pending'] as const,
    pendingFor: (filters: unknown) => ['reviews', 'pending', filters] as const,
  },
}));

const { listSavedViewsMock } = vi.hoisted(() => ({
  listSavedViewsMock: vi.fn(() => Promise.resolve([] as SavedView[])),
}));
vi.mock('@/api/savedViews', async () => ({
  ...(await vi.importActual<typeof import('@/api/savedViews')>('@/api/savedViews')),
  listSavedViews: listSavedViewsMock,
}));

const { QueryReviewsTab } = await import('./QueryReviewsTab');

function pendingPage(): PendingReviewsPage {
  return {
    content: [
      {
        id: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
        datasource: { id: 'ds-1', name: 'Prod PG' },
        submitted_by: {
          id: 'u-submitter',
          email: 'submitter@example.com',
        },
        sql_text: 'SELECT 1',
        query_type: 'SELECT',
        justification: 'why',
        ai_analysis: null,
        current_stage: 1,
        created_at: '2026-05-01T10:00:00Z',
      },
    ],
    page: 0,
    size: 20,
    total_elements: 1,
    total_pages: 1,
  };
}

function Pathname() {
  return <output data-testid="pathname">{useLocation().pathname}</output>;
}

function wrap(node: ReactNode, entry = '/reviews') {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[entry]}>
        <App>
          <ShortcutProvider>{node}</ShortcutProvider>
        </App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

describe('QueryReviewsTab — reject modal flow (AF-269)', () => {
  beforeEach(() => {
    listPendingReviewsMock.mockReset();
    approveQueryMock.mockReset();
    rejectQueryMock.mockReset();
    bulkDecideReviewsMock.mockReset();
    useAuthStore.setState({
      user: {
        id: 'u-reviewer',
        email: 'reviewer@example.com',
        display_name: 'Rev',
        role: 'REVIEWER',
        role_id: null,
        permissions: ['QUERY_SUBMIT_SELECT', 'QUERY_REVIEW'],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: 'en',
      },
      accessToken: 'token',
    });
  });

  it('opens the reject modal when the card Reject button is clicked', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());

    render(wrap(<QueryReviewsTab />));

    // Find the card's danger Reject button. There are two: the one inside the
    // card, and one in the modal once open. Pick the first by getAllByRole.
    const rejectButtons = await screen.findAllByRole('button', {
      name: /Reject/,
    });
    await act(async () => {
      fireEvent.click(rejectButtons[0]!);
    });

    // Modal title appears in DOM via portal.
    expect(await screen.findByText('Reject query')).toBeInTheDocument();
    expect(screen.getByPlaceholderText(/Explain why/)).toBeInTheDocument();
  });

  it('fires rejectQuery with the typed comment when the modal confirm is clicked', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());
    rejectQueryMock.mockResolvedValue({
      query_request_id: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
      decision_id: 'd-1',
      decision: 'REJECTED',
      resulting_status: 'REJECTED',
      idempotent_replay: false,
    });

    render(wrap(<QueryReviewsTab />));

    const cardRejectButtons = await screen.findAllByRole('button', {
      name: /Reject/,
    });
    await act(async () => {
      fireEvent.click(cardRejectButtons[0]!);
    });

    const textarea = await screen.findByPlaceholderText(/Explain why/);
    await act(async () => {
      fireEvent.change(textarea, { target: { value: 'too risky' } });
    });

    // Now find the confirm button in the modal (it has the same accessible
    // name "Reject" — the icon-less Modal okButton is the last one).
    const modalRejectButtons = screen.getAllByRole('button', { name: /Reject/ });
    const confirm = modalRejectButtons[modalRejectButtons.length - 1]!;
    await act(async () => {
      fireEvent.click(confirm);
    });

    await waitFor(() => {
      expect(rejectQueryMock).toHaveBeenCalledWith(
        'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
        'too risky',
      );
    });
  });

  it('does not show the bulk action bar until a row is selected', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());

    render(wrap(<QueryReviewsTab />));

    await screen.findByText('submitter@example.com');
    expect(screen.queryByText(/selected/)).toBeNull();
    expect(
      screen.queryByRole('button', { name: /Approve selected/ }),
    ).toBeNull();
  });

  it('shows the bulk action bar and fires bulkDecideReviews on Approve selected', async () => {
    const ids = ['aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee'];
    listPendingReviewsMock.mockResolvedValue(pendingPage());
    bulkDecideReviewsMock.mockResolvedValue({
      results: ids.map((id) => ({
        query_request_id: id,
        status: 'SUCCESS' as const,
        decision: 'APPROVED' as const,
        resulting_status: 'APPROVED' as const,
        decision_id: 'd-1',
        idempotent_replay: false,
      })),
    });

    render(wrap(<QueryReviewsTab />));

    // Wait for the table to render. Then click the row's checkbox.
    await screen.findByText('submitter@example.com');
    const checkboxes = screen.getAllByRole('checkbox');
    // First checkbox is the header select-all; the row checkboxes follow.
    await act(async () => {
      fireEvent.click(checkboxes[1]!);
    });

    // Sticky action bar appears with the count.
    expect(await screen.findByText('1 selected')).toBeInTheDocument();
    const approveSelected = screen.getByRole('button', { name: /Approve selected/ });
    await act(async () => {
      fireEvent.click(approveSelected);
    });

    // Bulk decision modal opens — click its confirm.
    expect(await screen.findByText('Approve selected queries')).toBeInTheDocument();
    const confirmButtons = screen.getAllByRole('button', { name: /Approve selected/ });
    // The first instance is the sticky bar button; the modal's primary button is the last.
    const confirm = confirmButtons[confirmButtons.length - 1]!;
    await act(async () => {
      fireEvent.click(confirm);
    });

    await waitFor(() => {
      expect(bulkDecideReviewsMock).toHaveBeenCalledWith({
        queryIds: ids,
        decision: 'APPROVED',
        comment: undefined,
      });
    });
  });

  it('blocks bulk reject confirm until a comment is typed', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());

    render(wrap(<QueryReviewsTab />));

    await screen.findByText('submitter@example.com');
    const checkboxes = screen.getAllByRole('checkbox');
    await act(async () => {
      fireEvent.click(checkboxes[1]!);
    });

    const rejectSelected = await screen.findByRole('button', {
      name: /Reject selected/,
    });
    await act(async () => {
      fireEvent.click(rejectSelected);
    });

    // Modal opens. The primary confirm (last "Reject selected" button) is disabled
    // until a comment is entered.
    const buttons = screen.getAllByRole('button', { name: /Reject selected/ });
    const modalConfirm = buttons[buttons.length - 1]!;
    expect(modalConfirm).toBeDisabled();

    const textarea = screen.getByPlaceholderText(/Comment that will apply/);
    await act(async () => {
      fireEvent.change(textarea, { target: { value: 'too risky' } });
    });

    await waitFor(() => {
      expect(modalConfirm).not.toBeDisabled();
    });
  });

  it('approve button on the card still fires approveQuery without opening a modal', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());
    approveQueryMock.mockResolvedValue({
      query_request_id: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
      decision_id: 'd-1',
      decision: 'APPROVED',
      resulting_status: 'APPROVED',
      idempotent_replay: false,
    });

    render(wrap(<QueryReviewsTab />));

    const approveBtn = await screen.findByRole('button', { name: /Approve/ });
    await act(async () => {
      fireEvent.click(approveBtn);
    });

    await waitFor(() => {
      expect(approveQueryMock).toHaveBeenCalledWith(
        'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
      );
    });
    // No reject modal should be visible.
    expect(screen.queryByText('Reject query')).toBeNull();
  });

  it('renders the approval-likelihood badge for a scored row (AF-645)', async () => {
    const page = pendingPage();
    page.content[0]!.approval_probability = 0.78;
    listPendingReviewsMock.mockResolvedValue(page);

    render(wrap(<QueryReviewsTab />));

    expect(await screen.findByTestId('approval-prediction-badge')).toHaveTextContent('78%');
    expect(
      screen.getByRole('columnheader', { name: 'Approval likelihood' }),
    ).toBeInTheDocument();
  });

  it('flags a row whose BLOCK rule findings stopped auto-approval (#865)', async () => {
    const page = pendingPage();
    page.content[0]!.sql_review_blocking_count = 2;
    listPendingReviewsMock.mockResolvedValue(page);

    render(wrap(<QueryReviewsTab />));

    expect(await screen.findByTestId('sql-review-blocking')).toHaveTextContent('2 block');
  });

  it('shows no blocking tag when no rule blocked the row (#865)', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());

    render(wrap(<QueryReviewsTab />));

    await screen.findByRole('columnheader', { name: 'Approval likelihood' });
    expect(screen.queryByTestId('sql-review-blocking')).toBeNull();
  });

  it('renders a dash in the approval-likelihood column for an unscored row (AF-645)', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());

    render(wrap(<QueryReviewsTab />));

    await screen.findByRole('columnheader', { name: 'Approval likelihood' });
    expect(await screen.findByTestId('approval-likelihood-empty')).toHaveTextContent('—');
    expect(screen.queryByTestId('approval-prediction-badge')).toBeNull();
  });

  it('shows approval progress and who approved on the row (#1363)', async () => {
    const page = pendingPage();
    page.content[0]!.review_progress = {
      current_stage: 1,
      stage_position: 1,
      total_stages: 1,
      required_approvals: 2,
      approvals_granted: 1,
      approvers: [{ id: 'u-ann', email: 'ann@example.com', display_name: 'Ann' }],
    };
    listPendingReviewsMock.mockResolvedValue(page);

    render(wrap(<QueryReviewsTab />));

    expect(await screen.findByText('1 of 2 approvals')).toBeInTheDocument();
    expect(screen.getByTestId('review-progress-approvers')).toHaveTextContent('Approved by Ann');
    expect(screen.getAllByText('Approvals').length).toBeGreaterThan(0);
  });

  it('leaves the progress column blank for a row without progress (#1363)', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());

    render(wrap(<QueryReviewsTab />));

    await screen.findAllByText('Approvals');
    expect(screen.queryByTestId('review-progress')).toBeNull();
  });

  it('tags a row the caller can only review through a delegation (#622)', async () => {
    const page = pendingPage();
    page.content[0]!.delegated_for = { id: 'delegator-1' };
    listPendingReviewsMock.mockResolvedValue(page);

    render(wrap(<QueryReviewsTab />));

    expect(await screen.findByTestId('delegated-tag')).toHaveTextContent('Delegated');
  });

  it('leaves the delegated column empty when the caller is eligible in their own right', async () => {
    listPendingReviewsMock.mockResolvedValue(pendingPage());

    render(wrap(<QueryReviewsTab />));

    await screen.findByRole('columnheader', { name: 'Delegated' });
    expect(screen.queryByTestId('delegated-tag')).toBeNull();
  });
});

describe('QueryReviewsTab — triage', () => {
  const second = 'bbbbbbbb-bbbb-cccc-dddd-eeeeeeeeeeee';

  function twoRows(): PendingReviewsPage {
    const page = pendingPage();
    const first = page.content[0]!;
    return {
      ...page,
      total_elements: 2,
      content: [
        first,
        { ...first, id: second, sql_text: 'DELETE FROM orders', justification: 'cleanup' },
      ],
    };
  }

  function stubSplit(matches: boolean) {
    const original = window.matchMedia;
    window.matchMedia = ((query: string) => ({
      matches,
      media: query,
      onchange: null,
      addListener: () => undefined,
      removeListener: () => undefined,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
      dispatchEvent: () => false,
    })) as unknown as typeof window.matchMedia;
    return () => {
      window.matchMedia = original;
    };
  }

  beforeEach(() => {
    listPendingReviewsMock.mockReset();
    approveQueryMock.mockReset();
    rejectQueryMock.mockReset();
    useAuthStore.setState({
      user: {
        id: 'u-reviewer',
        email: 'reviewer@example.com',
        display_name: 'Rev',
        role: 'REVIEWER',
        role_id: null,
        permissions: ['QUERY_SUBMIT_SELECT', 'QUERY_REVIEW'],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: 'en',
      },
      accessToken: 'token',
    });
  });

  it('removes an approved row at once and keeps it gone on success', async () => {
    listPendingReviewsMock.mockResolvedValue(twoRows());
    let resolve: () => void = () => undefined;
    approveQueryMock.mockReturnValue(new Promise<void>((r) => { resolve = r; }));
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('aaaaaaaa');

    fireEvent.keyDown(window, { key: 'a' });

    await waitFor(() => expect(screen.queryByText('aaaaaaaa')).toBeNull());
    expect(approveQueryMock.mock.calls[0]![0]).toBe('aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee');
    expect(screen.getByText('bbbbbbbb')).toBeInTheDocument();
    listPendingReviewsMock.mockResolvedValue({ ...twoRows(), content: [twoRows().content[1]!] });
    await act(async () => resolve());
    expect(await screen.findByText('Approved · forwarded to execution')).toBeInTheDocument();
  });

  it('restores the row when the server refuses the decision', async () => {
    listPendingReviewsMock.mockResolvedValue(twoRows());
    approveQueryMock.mockRejectedValue(problemError('nope'));
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('aaaaaaaa');

    fireEvent.keyDown(window, { key: 'A' });

    await waitFor(() => expect(approveQueryMock).toHaveBeenCalled());
    expect(await screen.findByText('aaaaaaaa')).toBeInTheDocument();
  });

  it('moves the selection with J/K and rejects the selected row with R', async () => {
    listPendingReviewsMock.mockResolvedValue(twoRows());
    rejectQueryMock.mockResolvedValue(undefined);
    const { container } = render(wrap(<QueryReviewsTab />));
    await screen.findByText('aaaaaaaa');
    const activeRow = () => container.querySelector('.af-triage-row-active');
    expect(activeRow()).toHaveTextContent('aaaaaaaa');

    fireEvent.keyDown(window, { key: 'j' });
    expect(activeRow()).toHaveTextContent('bbbbbbbb');
    fireEvent.keyDown(window, { key: 'k' });
    expect(activeRow()).toHaveTextContent('aaaaaaaa');
    fireEvent.keyDown(window, { key: 'j' });

    fireEvent.keyDown(window, { key: 'r' });
    const textarea = await screen.findByPlaceholderText(/Explain why/);
    fireEvent.change(textarea, { target: { value: 'too risky' } });
    fireEvent.click(document.querySelector('.ant-modal-footer .ant-btn-dangerous') as HTMLElement);

    await waitFor(() => expect(rejectQueryMock).toHaveBeenCalledWith(second, 'too risky'));
    expect(await screen.findByText('Rejected · submitter notified')).toBeInTheDocument();
    expect(document.querySelector('.ant-message-success')).toBeInTheDocument();
  });

  it('does not decide the selected request from the second key of a g sequence (#1478)', async () => {
    listPendingReviewsMock.mockResolvedValue(twoRows());
    approveQueryMock.mockResolvedValue(undefined);
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('aaaaaaaa');
    fireEvent.keyDown(window, { key: 'g' });
    fireEvent.keyDown(window, { key: 'a' });
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(approveQueryMock).not.toHaveBeenCalled();
    fireEvent.keyDown(window, { key: 'a' });
    await waitFor(() => expect(approveQueryMock).toHaveBeenCalledTimes(1));
  });

  it('leaves every key alone while a tour is open (#1472)', async () => {
    listPendingReviewsMock.mockResolvedValue(twoRows());
    approveQueryMock.mockResolvedValue(undefined);
    // No tour panel in the document: the context alone must switch the keys off.
    const page = (activeTourId: 'reviews' | null) => (
      <TourContext.Provider value={{ activeTourId, startTour: vi.fn(), closeTour: vi.fn() }}>
        {wrap(<><QueryReviewsTab /><Pathname /></>)}
      </TourContext.Provider>
    );
    const { rerender } = render(page('reviews'));
    await screen.findByText('aaaaaaaa');
    ['a', 'r', 'Enter'].forEach((key) => fireEvent.keyDown(window, { key }));
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(approveQueryMock).not.toHaveBeenCalled();
    expect(rejectQueryMock).not.toHaveBeenCalled();
    expect(document.querySelector('.ant-modal-wrap')).toBeNull();
    expect(screen.getByTestId('pathname')).toHaveTextContent('/reviews');

    // The same key acts again once the tour is over.
    rerender(page(null));
    fireEvent.keyDown(window, { key: 'a' });
    await waitFor(() => expect(approveQueryMock).toHaveBeenCalledTimes(1));
  });

  it('lists the shortcuts from the ? key', async () => {
    listPendingReviewsMock.mockResolvedValue(twoRows());
    render(wrap(<><QueryReviewsTab /><ShortcutCheatSheet /></>));
    await screen.findByText('aaaaaaaa');
    fireEvent.keyDown(window, { key: '?' });
    expect(await screen.findByText('Next request')).toBeInTheDocument();
  });

  it('shows the selected request in the side preview on a wide screen', async () => {
    const restore = stubSplit(true);
    try {
      listPendingReviewsMock.mockResolvedValue(twoRows());
      approveQueryMock.mockResolvedValue(undefined);
      render(wrap(<QueryReviewsTab />));
      // Role queries crawl in a tree this deep under jsdom; the panel is addressed by its class.
      await screen.findByText('aaaaaaaa', { selector: '.af-preview-id' });
      const preview = document.querySelector('.af-preview') as HTMLElement;
      expect(preview).toHaveAttribute('aria-label', 'Request preview');
      expect(preview.closest('[data-tour="reviews-preview"]')).not.toBeNull();
      expect(preview).toHaveTextContent('why');

      fireEvent.click(screen.getByText('bbbbbbbb'));
      expect(preview).toHaveTextContent('cleanup');
      expect(screen.getByText(/Open full details/).closest('a'))
        .toHaveAttribute('href', `/queries/${second}`);

      fireEvent.click(preview.querySelector('.ant-btn-primary') as HTMLElement);
      await waitFor(() => expect(approveQueryMock.mock.calls[0]![0]).toBe(second));
    } finally {
      restore();
    }
  });

  it('no longer offers the Recently decided filter', async () => {
    listPendingReviewsMock.mockResolvedValue(twoRows());
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('aaaaaaaa');
    expect(screen.queryByText('Recently decided')).toBeNull();
  });
});

describe('QueryReviewsTab — pagination (#1364)', () => {
  function rows(count: number, pageIndex: number, total: number): PendingReviewsPage {
    const first = pendingPage().content[0]!;
    return {
      content: Array.from({ length: count }, (_, i) => ({
        ...first,
        id: `${String(pageIndex)}${String(i).padStart(7, '0')}-bbbb-cccc-dddd-eeeeeeeeeeee`,
      })),
      page: pageIndex,
      size: 20,
      total_elements: total,
      total_pages: Math.ceil(total / 20),
    };
  }

  function requestedPages(): (number | undefined)[] {
    return listPendingReviewsMock.mock.calls.map(
      (call) => (call[0] as { page?: number }).page,
    );
  }

  async function goToPage(label: string) {
    // The handler sits on the control inside the pager's <li>, not on the <li> itself.
    const item = await screen.findByTitle(label);
    await act(async () => {
      fireEvent.click(item.querySelector('a, button') ?? item);
    });
  }

  beforeEach(() => {
    usePreferencesStore.setState({ listColumns: {} });
    listPendingReviewsMock.mockReset();
    approveQueryMock.mockReset();
    useAuthStore.setState({
      user: {
        id: 'u-reviewer',
        email: 'reviewer@example.com',
        display_name: 'Rev',
        role: 'REVIEWER',
        role_id: null,
        permissions: ['QUERY_SUBMIT_SELECT', 'QUERY_REVIEW'],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: 'en',
      },
      accessToken: 'token',
    });
  });

  it('lists every row of the page, not just the first eight', async () => {
    listPendingReviewsMock.mockResolvedValue(rows(12, 0, 12));
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000011');
    expect(screen.getAllByRole('button', { name: /Approve/ })).toHaveLength(12);
  });

  it('no longer offers the Assigned to you / All pending switch', async () => {
    listPendingReviewsMock.mockResolvedValue(rows(12, 0, 12));
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000000');
    expect(screen.queryByText(/Assigned to you/)).toBeNull();
    expect(screen.queryByText(/All pending/)).toBeNull();
  });

  it('asks the server for one ordered page and pages by its total', async () => {
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(page === 0 ? rows(20, 0, 45) : rows(20, page, 45)),
    );
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000000');
    expect(listPendingReviewsMock).toHaveBeenCalledWith({
      page: 0,
      size: 20,
    });
    // 45 rows at 20 a page: three pages, from the server's total rather than the rows in hand.
    expect(screen.getByTitle('3')).toBeTruthy();
    expect(screen.queryByTitle('4')).toBeNull();

    await goToPage('2');
    await screen.findByText('10000000');
    expect(listPendingReviewsMock).toHaveBeenLastCalledWith({
      page: 1,
      size: 20,
    });
  });

  it('restores the sort and page from the URL, with a tie-breaker for oldest first (#1506)', async () => {
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(rows(20, page, 45)),
    );
    render(wrap(<QueryReviewsTab />, '/reviews?tab=queries&sort=createdAt,asc&page=1'));
    await screen.findByText('10000000');
    expect(listPendingReviewsMock.mock.calls).toEqual([
      [{ page: 1, size: 20, sort: 'createdAt,id,asc' }],
    ]);
  });

  it('sorts from the Created header, back on the first page and without a selection', async () => {
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(rows(20, page, 45)),
    );
    const { container } = render(
      wrap(
        <>
          <QueryReviewsTab />
          <Pathname />
        </>,
        '/reviews?page=1',
      ),
    );
    await screen.findByText('10000000');
    await act(async () => {
      fireEvent.click(screen.getAllByRole('checkbox')[1]!);
    });
    expect(screen.getByRole('toolbar')).toBeTruthy();

    const header = container.querySelector('.ant-table-column-has-sorters')!;
    await act(async () => {
      fireEvent.click(header);
    });
    await screen.findByText('00000000');
    expect(listPendingReviewsMock).toHaveBeenLastCalledWith({
      page: 0,
      size: 20,
      sort: 'createdAt,id,asc',
    });
    expect(screen.queryByRole('toolbar')).toBeNull();

    // Enter on the header sorts too, and does not open the selected request.
    fireEvent.keyDown(window, { key: 'j' });
    await act(async () => {
      fireEvent.keyDown(container.querySelector('.ant-table-column-has-sorters')!, {
        key: 'Enter',
        keyCode: 13,
      });
    });
    expect(screen.getByTestId('pathname')).toHaveTextContent(/^\/reviews$/);
    await waitFor(() =>
      expect(listPendingReviewsMock).toHaveBeenLastCalledWith({ page: 0, size: 20 }),
    );
  });

  it('applies a saved view: its sort and columns, without the ticked rows (#1507)', async () => {
    usePreferencesStore.setState({ listColumns: {} });
    listPendingReviewsMock.mockResolvedValue(rows(2, 0, 2));
    listSavedViewsMock.mockResolvedValueOnce([
      {
        id: 'v-1',
        list: 'reviews_queries',
        name: 'Oldest first',
        is_default: false,
        state: { v: 1, filters: {}, sort: 'createdAt,asc', hidden_columns: ['datasource'] },
        created_at: '',
        updated_at: '',
      },
    ]);
    const { container } = render(wrap(<QueryReviewsTab />, '/reviews?tab=queries'));
    await screen.findByText('00000000');
    fireEvent.click(screen.getAllByRole('checkbox')[1]!);
    expect(screen.getByRole('toolbar')).toBeTruthy();

    fireEvent.mouseDown(screen.getByLabelText('Saved views'));
    fireEvent.click(await screen.findByTitle('Oldest first'));
    await waitFor(() =>
      expect(listPendingReviewsMock).toHaveBeenLastCalledWith({
        page: 0,
        size: 20,
        sort: 'createdAt,id,asc',
      }),
    );
    expect(screen.queryByRole('toolbar')).toBeNull();
    await waitFor(() =>
      expect(container.querySelector('thead')!.textContent).not.toContain('Datasource'),
    );
  });

  it('hides a chosen column but never the row status or the actions', async () => {
    usePreferencesStore.setState({
      listColumns: { reviews_queries: ['datasource', 'status', 'actions', 'id'] },
    });
    listPendingReviewsMock.mockResolvedValue(rows(1, 0, 1));
    const { container } = render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000000');
    const titles = container.querySelector('thead')!.textContent;
    expect(titles).not.toContain('Datasource');
    for (const title of ['ID', 'Status', 'Actions']) expect(titles).toContain(title);
  });

  it('drops the bulk selection when the page changes', async () => {
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(rows(20, page, 45)),
    );
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000000');
    await act(async () => {
      fireEvent.click(screen.getAllByRole('checkbox')[1]!);
    });
    expect(screen.getByRole('toolbar')).toBeTruthy();

    await goToPage('2');
    await screen.findByText('10000000');
    expect(screen.queryByRole('toolbar')).toBeNull();
  });

  it('falls back to the last page when the current one is past the end', async () => {
    // Page 2 held the queue's last row; by the time it is asked for, the queue has shrunk.
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(page === 0 ? rows(20, 0, 21) : { ...rows(0, page, 20), total_pages: 1 }),
    );
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000000');
    await goToPage('2');
    await waitFor(() => expect(requestedPages()).toEqual([0, 1, 0]));
    expect(await screen.findByText('00000000')).toBeTruthy();
    expect(screen.queryByText('All caught up')).toBeNull();
  });

  it('keeps the pager when a page comes back empty but others remain', async () => {
    // The server filters each page after loading it, so page 1 can be empty with rows on page 2.
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(page === 0 ? rows(0, 0, 45) : rows(5, page, 45)),
    );
    render(wrap(<QueryReviewsTab />));
    expect(await screen.findByText('Nothing to decide on this page')).toBeTruthy();
    expect(screen.queryByText('All caught up')).toBeNull();

    await goToPage('2');
    expect(await screen.findByText('10000000')).toBeTruthy();
  });

  it('keeps the pager while the last row of a later page is being decided', async () => {
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      Promise.resolve(page === 0 ? rows(20, 0, 21) : rows(1, page, 21)),
    );
    approveQueryMock.mockReturnValue(new Promise<void>(() => undefined));
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000000');
    await goToPage('2');
    await screen.findByText('10000000');

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /Approve/ }));
    });
    await waitFor(() => expect(screen.queryByText('10000000')).toBeNull());
    expect(screen.queryByText('All caught up')).toBeNull();
    expect(screen.getByTitle('1')).toBeTruthy();
  });

  it('hides the previous page\'s rows while the next page loads', async () => {
    let release: (page: PendingReviewsPage) => void = () => undefined;
    listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
      page === 0
        ? Promise.resolve(rows(20, 0, 45))
        : new Promise<PendingReviewsPage>((resolve) => { release = resolve; }),
    );
    render(wrap(<QueryReviewsTab />));
    await screen.findByText('00000000');
    await goToPage('2');
    // Page 1's rows would otherwise stay clickable under page 2's cache key.
    await waitFor(() => expect(screen.queryByText('00000000')).toBeNull());
    expect(screen.queryAllByRole('button', { name: /Approve/ })).toHaveLength(0);
    expect(screen.getByTitle('3')).toBeTruthy();

    await act(async () => { release(rows(20, 1, 45)); });
    expect(await screen.findByText('10000000')).toBeTruthy();
  });

  it('drops a ticked row from the bulk selection once it leaves the page', async () => {
    let calls = 0;
    listPendingReviewsMock.mockImplementation(() => {
      calls += 1;
      const page = rows(3, 0, 3);
      // The refetch after the first load no longer carries the first row.
      return Promise.resolve(calls === 1 ? page : { ...page, content: page.content.slice(1) });
    });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <MemoryRouter>
          <App>
            <QueryReviewsTab />
          </App>
        </MemoryRouter>
      </QueryClientProvider>,
    );
    await screen.findByText('00000000');
    await act(async () => {
      fireEvent.click(screen.getAllByRole('checkbox')[1]!);
    });
    expect(screen.getByRole('toolbar')).toBeTruthy();

    await act(async () => {
      await client.invalidateQueries({ queryKey: ['reviews'] });
    });
    await waitFor(() => expect(screen.queryByText('00000000')).toBeNull());
    expect(screen.queryByRole('toolbar')).toBeNull();
  });

  describe('when the queue cannot be loaded (#1511)', () => {
    function mount(entry = '/reviews') {
      const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
      const view = render(
        <QueryClientProvider client={client}>
          <MemoryRouter initialEntries={[entry]}>
            <App>
              <QueryReviewsTab />
            </App>
          </MemoryRouter>
        </QueryClientProvider>,
      );
      const event = () =>
        act(() => void client.invalidateQueries({ queryKey: ['reviews', 'pending'] }));
      return { ...view, event };
    }
    const loadError = () => screen.findByTestId('reviews-load-error');

    it('never claims the queue is empty, and loads it on retry', async () => {
      listPendingReviewsMock
        .mockRejectedValueOnce(problemError('The replica is down'))
        .mockResolvedValue(rows(3, 0, 3));
      mount();
      const block = await loadError();
      expect(block).toHaveTextContent('Could not load the review queue');
      expect(block).toHaveTextContent('The replica is down');
      expect(screen.queryByText('All caught up')).toBeNull();

      fireEvent.click(screen.getByText('Retry'));
      expect(await screen.findByText('00000000')).toBeInTheDocument();
      expect(screen.queryByTestId('reviews-load-error')).toBeNull();
    });

    it('keeps the error, not a skeleton, while an event reads the queue again', async () => {
      listPendingReviewsMock.mockRejectedValueOnce(problemError('The replica is down'));
      const view = mount();
      await loadError();
      listPendingReviewsMock.mockReturnValue(new Promise(() => undefined));
      view.event();
      const block = await loadError();
      await waitFor(() => expect(block.querySelector('.ant-btn-loading')).not.toBeNull());
      expect(block).toHaveTextContent('The replica is down');
      expect(view.container.querySelector('.ant-skeleton')).toBeNull();
      expect(screen.queryByText('All caught up')).toBeNull();
    });

    it('keeps the error of a later page while that page is read again', async () => {
      listPendingReviewsMock.mockImplementation(({ page }: { page: number }) =>
        page === 0 ? Promise.resolve(rows(20, 0, 45)) : Promise.reject(problemError('down')),
      );
      const view = mount();
      await goToPage('2');
      await loadError();
      listPendingReviewsMock.mockReturnValue(new Promise(() => undefined));
      view.event();
      const block = await loadError();
      await waitFor(() => expect(block.querySelector('.ant-btn-loading')).not.toBeNull());
      expect(view.container.querySelector('.ant-table')).toBeNull();
    });

    it('keeps the rows when a refresh fails, but not an "all caught up"', async () => {
      listPendingReviewsMock.mockResolvedValueOnce(rows(3, 0, 3));
      const withRows = mount();
      await screen.findByText('00000000');
      listPendingReviewsMock.mockRejectedValue(problemError('down'));
      withRows.event();
      await loadError();
      expect(screen.getByText('00000000')).toBeInTheDocument();
      withRows.unmount();

      listPendingReviewsMock.mockReset().mockResolvedValueOnce(rows(0, 0, 0));
      const empty = mount();
      await screen.findByText('All caught up');
      listPendingReviewsMock.mockRejectedValue(problemError('down'));
      empty.event();
      await loadError();
      expect(screen.queryByText('All caught up')).toBeNull();
    });
  });
});
