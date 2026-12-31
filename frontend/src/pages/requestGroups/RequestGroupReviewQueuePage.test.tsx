import { act, fireEvent, render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import '@/i18n';
import { TourContext } from '@/components/tour/tourContext';
import { ShortcutProvider } from '@/shortcuts/ShortcutProvider';
import type { PendingGroupReviewPage } from '@/types/api';

const { listPendingGroupReviewsMock, approveRequestGroupMock, rejectRequestGroupMock } = vi.hoisted(
  () => ({
    listPendingGroupReviewsMock: vi.fn(),
    approveRequestGroupMock: vi.fn(),
    rejectRequestGroupMock: vi.fn(),
  }),
);

vi.mock('@/api/requestGroups', async () => ({
  ...(await vi.importActual<typeof import('@/api/requestGroups')>('@/api/requestGroups')),
  listPendingGroupReviews: listPendingGroupReviewsMock,
  approveRequestGroup: approveRequestGroupMock,
  rejectRequestGroup: rejectRequestGroupMock,
}));

const { default: RequestGroupReviewQueuePage } = await import('./RequestGroupReviewQueuePage');

const queue: PendingGroupReviewPage = {
  content: [
    {
      request_group_id: 'group-1',
      name: 'Close the quarter',
      submitted_by_user_id: 'u-submitter',
      submitted_by_display_name: 'Sam',
      member_count: 2,
      ai_risk_level: null,
      ai_risk_score: null,
      current_stage: 1,
      required_approvals: 1,
      created_at: '2026-05-01T10:00:00Z',
    },
  ],
  page: 0,
  size: 20,
  total_elements: 1,
  total_pages: 1,
  last: true,
};

function LocationProbe() {
  return <output data-testid="location">{useLocation().pathname}</output>;
}

function page(client: QueryClient, activeTourId: 'reviews' | null) {
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/request-group-reviews']}>
        <App>
          <TourContext.Provider value={{ activeTourId, startTour: vi.fn(), closeTour: vi.fn() }}>
            <ShortcutProvider>
              <RequestGroupReviewQueuePage />
              <LocationProbe />
            </ShortcutProvider>
          </TourContext.Provider>
        </App>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

const newClient = () => new QueryClient({ defaultOptions: { queries: { retry: false } } });

describe('RequestGroupReviewQueuePage', () => {
  beforeEach(() => {
    listPendingGroupReviewsMock.mockReset().mockResolvedValue(queue);
    approveRequestGroupMock.mockReset().mockResolvedValue(undefined);
    rejectRequestGroupMock.mockReset().mockResolvedValue(undefined);
  });

  it('approves the selected group from the keyboard, after a confirmation', async () => {
    render(page(newClient(), null));
    await screen.findByText('Close the quarter');
    fireEvent.keyDown(window, { key: 'a' });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(approveRequestGroupMock).not.toHaveBeenCalled();
    fireEvent.click(document.querySelector('.ant-modal-footer .ant-btn-primary')!);
    await vi.waitFor(() => expect(approveRequestGroupMock).toHaveBeenCalledWith('group-1', ''));
  });

  it('leaves every key alone while a tour is open (#1472)', async () => {
    // No tour panel in the document: the context alone must switch the keys off.
    const client = newClient();
    const { rerender } = render(page(client, 'reviews'));
    await screen.findByText('Close the quarter');
    ['a', 'r', 'Enter'].forEach((key) => fireEvent.keyDown(window, { key }));
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByTestId('location')).toHaveTextContent('/request-group-reviews');
    // The same key acts again once the tour is over.
    rerender(page(client, null));
    fireEvent.keyDown(window, { key: 'r' });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
  });
});
