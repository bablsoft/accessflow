import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { useAuthStore } from '@/store/authStore';
import type { GovernancePreset, GovernancePresetItem, GovernancePresetList } from '@/types/api';
import { problemError } from '@/mocks/problemError';

const { listPresets, applyPreset } = vi.hoisted(() => ({
  listPresets: vi.fn(),
  applyPreset: vi.fn(),
}));

vi.mock('@/api/governancePresets', async () => {
  const actual =
    await vi.importActual<typeof import('@/api/governancePresets')>('@/api/governancePresets');
  return { ...actual, listGovernancePresets: listPresets, applyGovernancePreset: applyPreset };
});

vi.mock('@/api/sqlReview', async () => {
  const actual = await vi.importActual<typeof import('@/api/sqlReview')>('@/api/sqlReview');
  return { ...actual, getSqlReviewRules: vi.fn().mockResolvedValue([]) };
});

const { GovernancePresetsPage } = await import('./GovernancePresetsPage');

const ALL_THREE = ['REVIEW_PLAN_MANAGE', 'ROUTING_POLICY_MANAGE', 'SQL_REVIEW_MANAGE'];
const DATASOURCE_ADMIN = [...ALL_THREE, 'DATASOURCE_MANAGE'];

const signIn = (permissions: string[]) =>
  useAuthStore.setState({ user: { permissions } as AuthUser, accessToken: 't' });

function item(over: Partial<GovernancePresetItem> = {}): GovernancePresetItem {
  return {
    item_key: 'policy_auto_approve_reads',
    kind: 'ROUTING_POLICY',
    name: 'Quick start — auto-approve reads',
    status: 'WILL_CREATE',
    routing_policy: { action: 'AUTO_APPROVE', reason: 'Read-only query.' },
    ...over,
  };
}

const existingPolicy = item({
  item_key: 'policy_reject_unfiltered_writes',
  name: 'Quick start — reject UPDATE / DELETE without WHERE',
  status: 'SKIPPED',
  skip_reason: 'NAME_EXISTS',
  existing_id: 'pol-1',
});

const presets: GovernancePreset[] = [
  { key: 'SMALL_TEAM', items: [existingPolicy, item()] },
  { key: 'REGULATED', items: [existingPolicy] },
  { key: 'DEV_ONLY', items: [item()] },
];

const list = (over: Partial<GovernancePresetList> = {}): GovernancePresetList => ({
  has_datasources: false,
  presets,
  ...over,
});

function renderPage(
  // The app's own default, so a test sees the caching the user gets.
  client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 30_000 } } }),
) {
  const invalidate = vi.spyOn(client, 'invalidateQueries');
  const { unmount } = render(
    <QueryClientProvider client={client}>
      <App>
        <MemoryRouter>
          <GovernancePresetsPage />
        </MemoryRouter>
      </App>
    </QueryClientProvider>,
  );
  return { client, invalidate, unmount };
}

/** The card holding a preset, so text queries stay cheap and unambiguous. */
async function card(name: string): Promise<HTMLElement> {
  const heading = await screen.findByText(name, { selector: 'h2' });
  return heading.closest('section') as HTMLElement;
}

const applyButton = (scope: HTMLElement) =>
  within(scope).getByText('Apply preset').closest('button') as HTMLButtonElement;

async function confirmDialog(): Promise<HTMLElement> {
  // Ant Design renders a confirm's title twice: once as the dialog's label, once visibly.
  const [title] = await screen.findAllByText('Apply the “Small team” preset?');
  return title!.closest('.ant-modal') as HTMLElement;
}

async function applySmallTeam() {
  fireEvent.click(applyButton(await card('Small team')));
  const dialog = await confirmDialog();
  fireEvent.click(within(dialog).getByText('Apply preset'));
}

describe('GovernancePresetsPage (#1436)', () => {
  beforeEach(() => {
    listPresets.mockReset();
    applyPreset.mockReset();
    listPresets.mockResolvedValue(list());
    signIn(DATASOURCE_ADMIN);
  });

  it('shows a card per preset with the status the server gave each item', async () => {
    renderPage();
    const small = await card('Small team');
    await card('Regulated');
    await card('Development only');

    expect(within(small).getByText('Will be created')).toBeInTheDocument();
    expect(within(small).getByText('Already exists — skipped')).toBeInTheDocument();
    expect(small).toHaveTextContent('An object with this name already exists.');
    expect(within(small).getByText('View it')).toHaveAttribute('href', '/admin/routing-policies');
    expect(applyPreset).not.toHaveBeenCalled();
  });

  it('warns only when the organization already has datasources', async () => {
    listPresets.mockResolvedValue(list({ has_datasources: true }));
    renderPage();
    expect(await screen.findByText('You already have datasources')).toBeInTheDocument();
  });

  it('shows no such warning on a fresh organization', async () => {
    renderPage();
    await card('Small team');
    expect(screen.queryByText('You already have datasources')).toBeNull();
  });

  it('disables Apply on a preset whose every item already exists', async () => {
    renderPage();
    expect(applyButton(await card('Regulated'))).toBeDisabled();
    expect(applyButton(await card('Small team'))).toBeEnabled();
  });

  it('confirms with the items to create, applies by key, refreshes and shows the result', async () => {
    applyPreset.mockResolvedValue({
      key: 'SMALL_TEAM',
      items: [
        { ...existingPolicy, id: 'pol-1' },
        { ...item(), status: 'CREATED', id: 'pol-2' },
      ],
    });
    const { invalidate } = renderPage();

    fireEvent.click(applyButton(await card('Small team')));
    const dialog = await confirmDialog();
    expect(dialog).toHaveTextContent('Quick start — auto-approve reads (Routing policy)');
    expect(dialog).not.toHaveTextContent('reject UPDATE / DELETE without WHERE');
    expect(applyPreset).not.toHaveBeenCalled();
    fireEvent.click(within(dialog).getByText('Apply preset'));

    const small = await card('Small team');
    expect(await within(small).findByText('“Small team” applied')).toBeInTheDocument();
    expect(applyPreset.mock.calls[0]?.[0]).toBe('SMALL_TEAM');
    expect(invalidate.mock.calls.map(([filter]) => filter?.queryKey?.[0])).toEqual([
      'governancePresets',
      'reviewPlans',
      'routingPolicies',
      'sqlReview',
      'setupProgress',
    ]);
    const panel = within(small).getByRole('alert');
    expect([...panel.querySelectorAll('a')].map((a) => a.getAttribute('href'))).toEqual([
      '/admin/review-plans',
      '/admin/routing-policies',
      '/admin/sql-review',
    ]);
    expect(panel).toHaveTextContent(
      'Already existed and skipped: Quick start — reject UPDATE / DELETE without WHERE (Routing policy)',
    );
    expect(panel).toHaveTextContent('Add a datasource');
  });

  it('offers no datasource shortcut when there already is one', async () => {
    listPresets.mockResolvedValue(list({ has_datasources: true }));
    applyPreset.mockResolvedValue({
      key: 'SMALL_TEAM',
      items: [{ ...item(), status: 'CREATED', id: 'pol-2' }],
    });
    renderPage();
    await applySmallTeam();
    await screen.findByText('“Small team” applied');
    expect(screen.queryByText('Add a datasource')).toBeNull();
  });

  it('offers no datasource shortcut to someone who may not create one', async () => {
    signIn(ALL_THREE);
    applyPreset.mockResolvedValue({
      key: 'SMALL_TEAM',
      items: [{ ...item(), status: 'CREATED', id: 'pol-2' }],
    });
    renderPage();
    await applySmallTeam();
    await screen.findByText('“Small team” applied');
    expect(screen.queryByText('Add a datasource')).toBeNull();
  });

  it('asks the server again on every visit, because other pages change the answer', async () => {
    const first = renderPage();
    await card('Small team');
    first.unmount();
    listPresets.mockResolvedValue(list({ has_datasources: true }));
    renderPage(first.client);
    expect(await screen.findByText('You already have datasources')).toBeInTheDocument();
    expect(listPresets).toHaveBeenCalledTimes(2);
  });

  it('keeps the result on screen when the refetch after an apply fails', async () => {
    applyPreset.mockImplementation(() => {
      listPresets.mockRejectedValue(problemError('boom'));
      return Promise.resolve({
        key: 'SMALL_TEAM',
        items: [{ ...item(), status: 'CREATED', id: 'pol-2' }],
      });
    });
    const { client } = renderPage();
    await applySmallTeam();
    await screen.findByText('“Small team” applied');
    await waitFor(() =>
      expect(client.getQueryState(['governancePresets', 'list'])?.status).toBe('error'),
    );
    expect(screen.getByText('“Small team” applied')).toBeInTheDocument();
    expect(screen.queryByText('Could not load the governance presets')).toBeNull();
  });

  it('says so when the preview was stale and nothing was created', async () => {
    applyPreset.mockResolvedValue({ key: 'SMALL_TEAM', items: [{ ...existingPolicy, id: 'p' }] });
    renderPage();
    await applySmallTeam();
    expect(await screen.findByText(/Nothing was created/)).toBeInTheDocument();
    expect(screen.queryByText('“Small team” applied')).toBeNull();
  });

  it('surfaces the server detail on a failure and refetches the preview', async () => {
    applyPreset.mockRejectedValue(
      new AxiosError('Request failed', 'ERR_BAD_REQUEST', undefined, undefined, {
        status: 409,
        // Spring fills in the reason phrase as the title; the detail is the useful half.
        data: { title: 'Conflict', detail: 'A review plan with this name already exists.' },
      } as AxiosResponse),
    );
    renderPage();
    await applySmallTeam();
    expect(
      await screen.findByText('A review plan with this name already exists.'),
    ).toBeInTheDocument();
    await waitFor(() => expect(listPresets).toHaveBeenCalledTimes(2));
    expect(screen.queryByText('“Small team” applied')).toBeNull();
  });

  it('shows the load error, and retries', async () => {
    listPresets.mockRejectedValueOnce(problemError('boom'));
    renderPage();
    expect(await screen.findByText('Could not load the governance presets')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Retry'));
    await card('Small team');
  });

  it('names the missing permission and asks the server for nothing', () => {
    signIn(['REVIEW_PLAN_MANAGE', 'ROUTING_POLICY_MANAGE']);
    renderPage();
    expect(screen.getByText('You cannot use governance presets')).toBeInTheDocument();
    expect(screen.getByText(/You are missing: .*SQL review/i)).toBeInTheDocument();
    expect(listPresets).not.toHaveBeenCalled();
  });
});
