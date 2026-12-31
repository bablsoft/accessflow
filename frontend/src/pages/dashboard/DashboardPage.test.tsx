import { afterEach, describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import type {
  AccessRequestPage,
  AnomalyPage,
  AttestationItemPage,
  DeploymentEnvironmentVersionPage,
  DashboardSummary,
  DashboardSuggestions,
  DigestSubscription,
  MyQueryTrends,
  RequestGroupPage,
} from '@/types/api';

const {
  fetchSummary,
  fetchTrends,
  fetchApiTrends,
  fetchSuggestions,
  dismissSuggestion,
  fetchDigest,
  setDigest,
  exportSummary,
  listMine,
  listWorklist,
  listAccess,
  listGroups,
  listVersions,
  listQueries,
  listApis,
  listDeployments,
  getCheckup,
  listSources,
  patchPreferences,
} = vi.hoisted(() => ({
  fetchSummary: vi.fn(),
  fetchTrends: vi.fn(),
  fetchApiTrends: vi.fn(),
  fetchSuggestions: vi.fn(),
  dismissSuggestion: vi.fn(),
  fetchDigest: vi.fn(),
  setDigest: vi.fn(),
  exportSummary: vi.fn(),
  listMine: vi.fn(),
  listWorklist: vi.fn(),
  listAccess: vi.fn(),
  listGroups: vi.fn(),
  listVersions: vi.fn(),
  listQueries: vi.fn(),
  listApis: vi.fn(),
  listDeployments: vi.fn(),
  getCheckup: vi.fn(),
  listSources: vi.fn(),
  patchPreferences: vi.fn(),
}));

vi.mock('@/api/dashboard', () => ({
  dashboardKeys: {
    all: ['dashboard'],
    summary: () => ['dashboard', 'summary'],
    trends: (f: unknown) => ['dashboard', 'trends', f],
    apiRequestTrends: (f: unknown) => ['dashboard', 'api-request-trends', f],
    suggestions: () => ['dashboard', 'suggestions'],
    digestSubscription: () => ['dashboard', 'digest-subscription'],
  },
  fetchDashboardSummary: fetchSummary,
  fetchMyQueryTrends: fetchTrends,
  fetchMyApiRequestTrends: fetchApiTrends,
  fetchDashboardSuggestions: fetchSuggestions,
  dismissDashboardSuggestion: dismissSuggestion,
  fetchDigestSubscription: fetchDigest,
  setDigestSubscription: setDigest,
  exportDashboardSummary: exportSummary,
}));

vi.mock('@/api/anomalies', async () => {
  const actual = await vi.importActual<typeof import('@/api/anomalies')>('@/api/anomalies');
  return { ...actual, listMyAnomalies: listMine };
});

vi.mock('@/api/attestation', async () => {
  const actual = await vi.importActual<typeof import('@/api/attestation')>('@/api/attestation');
  return { ...actual, listAttestationWorklist: listWorklist };
});

vi.mock('@/api/accessRequests', async () => {
  const actual =
    await vi.importActual<typeof import('@/api/accessRequests')>('@/api/accessRequests');
  return { ...actual, listMyAccessRequests: listAccess };
});

vi.mock('@/api/requestGroups', async () => {
  const actual =
    await vi.importActual<typeof import('@/api/requestGroups')>('@/api/requestGroups');
  return { ...actual, listRequestGroups: listGroups };
});

vi.mock('@/api/queries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/queries')>()),
  listQueries,
}));

vi.mock('@/api/apiRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/apiRequests')>()),
  listApiRequests: listApis,
}));

vi.mock('@/api/deploymentRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/deploymentRequests')>()),
  listDeploymentRequests: listDeployments,
}));

vi.mock('@/api/datasources', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/datasources')>()),
  listDatasources: listSources,
}));

vi.mock('@/api/preferences', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/preferences')>()),
  patchMyPreferences: patchPreferences,
}));

vi.mock('@/api/deploymentVersions', async () => {
  const actual =
    await vi.importActual<typeof import('@/api/deploymentVersions')>('@/api/deploymentVersions');
  return { ...actual, listDeploymentEnvironmentVersions: listVersions };
});

vi.mock('@/api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/admin')>()),
  getConfigurationCheckup: getCheckup,
}));

vi.mock('@/components/charts', async () => {
  const { bklitChartMocks } = await import('@/components/dashboard/chartsTestMocks');
  return bklitChartMocks();
});

import { preferenceKeys } from '@/api/preferences';
import { WhatsNewContext } from '@/components/onboarding/whatsNewContext';
import { ONBOARDING_KEY } from '@/hooks/useOnboardingState';
import type { WhatsNewRelease } from '@/config/whatsNew';
import { useAuthStore } from '@/store/authStore';
import { DASHBOARD_WIDGET_IDS, usePreferencesStore } from '@/store/preferencesStore';
import { pageOf, queryItem } from '@/mocks/myRequests';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';

const { default: DashboardPage } = await import('./DashboardPage');

/** `domains` omitted ⇒ the flags are absent from the payload, which must fail open (#926). */
function setRole(
  role: keyof typeof SYSTEM_ROLE_PERMISSIONS,
  domains?: {
    governs_apis?: boolean;
    governs_deployments?: boolean;
    offers_access_requests?: boolean;
    offers_erasure_requests?: boolean;
  },
) {
  useAuthStore.setState({
    user: {
      id: 'u-1',
      email: 'me@x.io',
      display_name: 'Me',
      role,
      role_id: null,
      permissions: SYSTEM_ROLE_PERMISSIONS[role],
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: null,
      ...(domains ?? {}),
    },
    accessToken: 'token',
  });
}

function summary(): DashboardSummary {
  return {
    pending_approvals_count: 3,
    open_queries_count: 7,
    open_anomalies_count: 1,
    open_suggestions_count: 2,
    open_api_requests_count: 4,
    pending_api_approvals_count: 5,
    status_counts: [
      { status: 'PENDING_REVIEW', count: 4 },
      { status: 'APPROVED', count: 3 },
    ],
    recent_queries: [
      {
        id: 'q1',
        datasource_id: 'ds1',
        datasource_name: 'Prod',
        query_type: 'SELECT',
        status: 'PENDING_REVIEW',
        ai_risk_level: 'LOW',
        ai_risk_score: 10,
        ai_failed: false,
        created_at: '2026-06-20T10:00:00Z',
      },
    ],
    recent_pending_approvals: [
      {
        query_request_id: 'q2',
        datasource_id: 'ds1',
        datasource_name: 'Prod',
        submitted_by_email: 'a@x.io',
        query_type: 'DELETE',
        ai_risk_level: 'HIGH',
        ai_risk_score: 80,
        current_stage: 1,
        created_at: '2026-06-20T11:00:00Z',
      },
    ],
    recent_api_requests: [
      {
        id: 'a1',
        connector_id: 'c1',
        connector_name: 'Payments API',
        verb: 'GET',
        request_path: '/v1/charges',
        write: false,
        status: 'PENDING_REVIEW',
        ai_risk_level: 'LOW',
        ai_risk_score: 12,
        created_at: '2026-06-20T12:00:00Z',
      },
    ],
    recent_pending_api_approvals: [
      {
        api_request_id: 'a2',
        connector_id: 'c1',
        connector_name: 'Payments API',
        submitted_by_user_id: 'u-9',
        verb: 'POST',
        request_path: '/v1/refunds',
        write: true,
        ai_risk_level: 'HIGH',
        ai_risk_score: 77,
        current_stage: 1,
        created_at: '2026-06-20T13:00:00Z',
      },
    ],
    open_deployments_count: 6,
    pending_deployment_approvals_count: 2,
    recent_deployments: [
      {
        id: 'd1',
        pipeline_id: 'p1',
        pipeline_name: 'Checkout',
        environment_id: 'e1',
        environment_name: 'prod',
        version: '1.4.2',
        status: 'EXECUTED',
        ai_risk_level: 'LOW',
        ai_risk_score: 12,
        outcome: 'SUCCEEDED',
        created_at: '2026-06-20T14:00:00Z',
      },
    ],
    recent_pending_deployment_approvals: [
      {
        deployment_request_id: 'd2',
        pipeline_id: 'p1',
        pipeline_name: 'Checkout',
        environment_id: 'e1',
        environment_name: 'prod',
        submitted_by_user_id: 'u-9',
        version: '1.4.3',
        ai_risk_level: 'HIGH',
        ai_risk_score: 88,
        current_stage: 1,
        created_at: '2026-06-20T15:00:00Z',
      },
    ],
  };
}

const emptyTrends: MyQueryTrends = { status_by_day: [], risk_by_day: [] };
const emptyApiTrends: MyQueryTrends = { status_by_day: [], risk_by_day: [] };
const emptySuggestions: DashboardSuggestions = { suggestions: [] };
const disabledDigest: DigestSubscription = { enabled: false, last_sent_at: null };
const emptyMine: AnomalyPage = { content: [], page: 0, size: 10, total_elements: 0, total_pages: 0 };
const emptyWorklist: AttestationItemPage = {
  content: [],
  page: 0,
  size: 5,
  total_elements: 0,
  total_pages: 0,
};
const emptyAccess: AccessRequestPage = {
  content: [],
  page: 0,
  size: 5,
  total_elements: 0,
  total_pages: 0,
};
const emptyVersions: DeploymentEnvironmentVersionPage = {
  content: [],
  page: 0,
  size: 5,
  total_elements: 0,
  total_pages: 0,
};
const emptyGroups: RequestGroupPage = {
  content: [],
  page: 0,
  size: 5,
  total_elements: 0,
  total_pages: 0,
  last: true,
};

/** With `onboarding`, the stored preferences count as read; without, the welcome card stays away. */
function renderPage(onboarding?: Record<string, unknown>, unseen: WhatsNewRelease[] = []) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  if (onboarding) {
    client.setQueryData(preferenceKeys.me(), { preferences: { [ONBOARDING_KEY]: onboarding } });
  }
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}>
      <App>
        <WhatsNewContext.Provider
          value={{ unseen, releases: unseen, markSeen: vi.fn(), openWhatsNew: vi.fn() }}
        >
          <MemoryRouter initialEntries={['/dashboard']}>{children}</MemoryRouter>
        </WhatsNewContext.Provider>
      </App>
    </QueryClientProvider>
  );
  return render(
    <Routes>
      <Route path="/dashboard" element={<DashboardPage />} />
      <Route path="/reviews" element={<div data-testid="reviews-page" />} />
      <Route path="/queries" element={<div data-testid="queries-page" />} />
    </Routes>,
    { wrapper },
  );
}

describe('DashboardPage', () => {
  beforeEach(() => {
    fetchSummary.mockResolvedValue(summary());
    fetchTrends.mockResolvedValue(emptyTrends);
    fetchApiTrends.mockResolvedValue(emptyApiTrends);
    fetchSuggestions.mockResolvedValue(emptySuggestions);
    fetchDigest.mockResolvedValue(disabledDigest);
    setDigest.mockResolvedValue({ enabled: true, last_sent_at: null });
    listMine.mockResolvedValue(emptyMine);
    listWorklist.mockResolvedValue(emptyWorklist);
    listAccess.mockResolvedValue(emptyAccess);
    listGroups.mockResolvedValue(emptyGroups);
    listVersions.mockResolvedValue(emptyVersions);
    for (const list of [listQueries, listApis, listDeployments]) {
      list.mockReset().mockResolvedValue(pageOf([]));
    }
    getCheckup.mockReset().mockResolvedValue({
      evaluated_at: '2026-06-20T10:00:00Z',
      summary: { critical: 0, warning: 0, info: 0 },
      areas: [],
      checks: [],
    });
    listSources.mockReset().mockResolvedValue(pageOf([]));
    patchPreferences.mockReset().mockResolvedValue({ preferences: {} });
    exportSummary.mockResolvedValue({ blob: new Blob(['x']), filename: 'dashboard-summary.pdf' });
    // jsdom lacks object-URL helpers used by the export download.
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    // Reset persisted widget prefs so all widgets show.
    localStorage.clear();
    usePreferencesStore.getState().resetDashboardWidgets();
    // ADMIN sees every widget (role gating, AF-498).
    setRole('ADMIN');
  });

  it('renders the summary counts and every widget for ADMIN', async () => {
    renderPage();
    await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());
    expect(within(screen.getByTestId('dashboard-stat-pending')).getByText('3')).toBeInTheDocument();
    expect(within(screen.getByTestId('dashboard-stat-open')).getByText('7')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-pendingApprovals')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-recentQueries')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-suggestions')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-anomalies')).toBeInTheDocument();
    // API Access Governance widgets + stat cards (AF-500).
    expect(screen.getByTestId('dashboard-widget-recentApiRequests')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-apiRequestTrends')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-pendingApiApprovals')).toBeInTheDocument();
    expect(within(screen.getByTestId('dashboard-stat-openApiRequests')).getByText('4')).toBeInTheDocument();
    expect(within(screen.getByTestId('dashboard-stat-pendingApiApprovals')).getByText('5')).toBeInTheDocument();
    // Redesign additions (AF-498 redesign).
    expect(screen.getByTestId('dashboard-widget-attestationsDue')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-myAccessRequests')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-myRequestGroups')).toBeInTheDocument();
    // Deployment governance widgets + stat cards (#926).
    expect(screen.getByTestId('dashboard-widget-pendingDeploymentApprovals')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-myDeployments')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-deploymentVersions')).toBeInTheDocument();
    expect(
      within(screen.getByTestId('dashboard-stat-openDeployments')).getByText('6'),
    ).toBeInTheDocument();
    expect(
      within(screen.getByTestId('dashboard-stat-pendingDeploymentApprovals')).getByText('2'),
    ).toBeInTheDocument();
    // Bklit chart widgets.
    expect(screen.getByTestId('dashboard-widget-riskMix')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-activityHeatmap')).toBeInTheDocument();
  });

  describe('the welcome card (#1470)', () => {
    const card = () => screen.queryByLabelText('Getting started');

    it('comes before the tiles for a new user', async () => {
      setRole('ANALYST');
      fetchSummary.mockResolvedValue({ ...summary(), status_counts: [] });
      renderPage({});
      await waitFor(() => expect(card()).toBeInTheDocument());
      expect(within(card()!).getByText('Get access to a datasource')).toBeInTheDocument();
      const tile = await screen.findByTestId('dashboard-stat-open');
      expect(card()!.compareDocumentPosition(tile)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
      // The page's own read of the summary serves the card too.
      expect(fetchSummary).toHaveBeenCalledTimes(1);
    });

    it('stays away from a user with a datasource and a query', async () => {
      setRole('ANALYST');
      listSources.mockResolvedValue({ ...pageOf([]), total_elements: 1 });
      renderPage({});
      await screen.findByTestId('dashboard-stat-open');
      await waitFor(() => expect(listSources).toHaveBeenCalledTimes(1));
      await listSources.mock.results[0]?.value;
      expect(card()).toBeNull();
    });

    it('goes away when dismissed', async () => {
      setRole('ANALYST');
      renderPage({});
      await waitFor(() => expect(card()).toBeInTheDocument());
      fireEvent.click(within(card()!).getByText('Dismiss'));
      await waitFor(() => expect(card()).toBeNull());
      expect(patchPreferences).toHaveBeenCalledExactlyOnceWith({
        [ONBOARDING_KEY]: { welcome_dismissed: true },
      });
    });

    it('checks for a datasource again on Refresh', async () => {
      setRole('ANALYST');
      renderPage({});
      await waitFor(() => expect(card()).toBeInTheDocument());
      listSources.mockResolvedValue({ ...pageOf([]), total_elements: 1 });
      fireEvent.click(screen.getByText('Refresh'));
      // The summary has queries, so this was the last open step.
      await waitFor(() => expect(card()).toBeNull());
    });
  });

  describe("the what's-new card (#1473)", () => {
    const NEWS: WhatsNewRelease[] = [{ version: '2.11.0', items: [{ id: 'help_menu' }] }];
    const news = () => screen.queryByRole('region', { name: "What's new in 2.11.0" });

    it('takes the place of the welcome card for an established user', async () => {
      setRole('ANALYST');
      listSources.mockResolvedValue({ ...pageOf([]), total_elements: 1 });
      renderPage({}, NEWS);
      await waitFor(() => expect(news()).toBeInTheDocument());
      expect(screen.queryByLabelText('Getting started')).toBeNull();
      const tile = await screen.findByTestId('dashboard-stat-open');
      expect(news()!.compareDocumentPosition(tile)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
      expect(listSources).toHaveBeenCalledTimes(1);
      expect(fetchSummary).toHaveBeenCalledTimes(1);
    });

    it('is never there together with the welcome card', async () => {
      setRole('ANALYST');
      renderPage({}, NEWS);
      await screen.findByLabelText('Getting started');
      expect(news()).toBeNull();
    });
  });

  describe('needs your attention (#1459)', () => {
    const widgetIds = () =>
      [...document.querySelectorAll('.af-dashboard-grid > *')].map((el) =>
        el.getAttribute('data-testid')?.replace('dashboard-widget-', ''),
      );

    it('leads a fresh layout, lists a request that needs the user, and collapses', async () => {
      listQueries.mockResolvedValue(pageOf([queryItem({ status: 'APPROVED' })]));
      setRole('ANALYST');
      renderPage();
      const widget = await screen.findByTestId('dashboard-widget-needsAttention');
      expect(widgetIds()[0]).toBe('needsAttention');
      const link = await within(widget).findByText('orders-db');
      expect(link).toHaveAttribute('href', '/queries/q-1');

      fireEvent.click(within(widget).getByLabelText('Collapse widget'));
      expect(within(widget).queryByText('orders-db')).not.toBeInTheDocument();
    });

    it('can be hidden', async () => {
      renderPage();
      await screen.findByTestId('dashboard-widget-needsAttention');
      fireEvent.click(screen.getByRole('button', { name: /customize/i }));
      const menu = await screen.findByRole('menu');
      fireEvent.click(within(menu).getByText('Needs your attention'));
      await waitFor(() =>
        expect(screen.queryByTestId('dashboard-widget-needsAttention')).not.toBeInTheDocument(),
      );
    });

    it('goes last in a layout stored before it shipped, which otherwise stays as it was', async () => {
      const stored = DASHBOARD_WIDGET_IDS.filter((id) => id !== 'needsAttention').reverse();
      usePreferencesStore.getState().reorderWidgets(stored);
      renderPage();
      await screen.findByTestId('dashboard-widget-needsAttention');
      expect(widgetIds()).toEqual([...stored, 'needsAttention']);
    });

    it('is not offered to a user who cannot submit, whose lists are then not read', async () => {
      setRole('AUDITOR');
      renderPage();
      await screen.findByRole('button', { name: /customize/i });
      expect(screen.queryByTestId('dashboard-widget-needsAttention')).not.toBeInTheDocument();
      expect(listQueries).not.toHaveBeenCalled();
    });

    it('is read again by Refresh', async () => {
      renderPage();
      await waitFor(() => expect(listDeployments).toHaveBeenCalledTimes(1));
      fireEvent.click(screen.getByRole('button', { name: /refresh/i }));
      for (const list of [listQueries, listApis, listDeployments]) {
        await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
      }
    });
  });

  describe('configuration health (#1466)', () => {
    it('shows the checkup, and Refresh runs it again', async () => {
      renderPage();
      const widget = await screen.findByTestId('dashboard-widget-configurationHealth');
      expect(await within(widget).findByText('No problems found')).toBeInTheDocument();
      expect(getCheckup).toHaveBeenCalledTimes(1);
      fireEvent.click(screen.getByRole('button', { name: /refresh/i }));
      await waitFor(() => expect(getCheckup).toHaveBeenCalledTimes(2));
    });

    it('is not offered without SETUP_PROGRESS_VIEW, and sends no request', async () => {
      setRole('ANALYST');
      renderPage();
      await screen.findByTestId('dashboard-widget-recentQueries');
      expect(screen.queryByTestId('dashboard-widget-configurationHealth')).not.toBeInTheDocument();
      expect(getCheckup).not.toHaveBeenCalled();
    });
  });

  describe('governance-domain visibility (#926)', () => {
    it('drops the API widgets for an organization that governs no APIs', async () => {
      setRole('ADMIN', { governs_apis: false, governs_deployments: true });
      renderPage();
      await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());

      expect(screen.queryByTestId('dashboard-widget-recentApiRequests')).not.toBeInTheDocument();
      expect(screen.queryByTestId('dashboard-widget-apiRequestTrends')).not.toBeInTheDocument();
      expect(screen.queryByTestId('dashboard-widget-pendingApiApprovals')).not.toBeInTheDocument();
      expect(screen.queryByTestId('dashboard-stat-openApiRequests')).not.toBeInTheDocument();
      expect(screen.getByTestId('dashboard-widget-myDeployments')).toBeInTheDocument();
    });

    it('drops the deployment widgets for an organization that governs no deployments', async () => {
      setRole('ADMIN', { governs_apis: true, governs_deployments: false });
      renderPage();
      await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());

      expect(
        screen.queryByTestId('dashboard-widget-pendingDeploymentApprovals'),
      ).not.toBeInTheDocument();
      expect(screen.queryByTestId('dashboard-widget-myDeployments')).not.toBeInTheDocument();
      expect(screen.queryByTestId('dashboard-widget-deploymentVersions')).not.toBeInTheDocument();
      expect(screen.queryByTestId('dashboard-stat-openDeployments')).not.toBeInTheDocument();
      expect(screen.getByTestId('dashboard-widget-recentApiRequests')).toBeInTheDocument();
    });

    it('leaves only the database widgets when the org governs neither domain', async () => {
      setRole('ADMIN', { governs_apis: false, governs_deployments: false });
      renderPage();
      await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());

      expect(screen.queryByTestId('dashboard-widget-recentApiRequests')).not.toBeInTheDocument();
      expect(screen.queryByTestId('dashboard-widget-myDeployments')).not.toBeInTheDocument();
      expect(screen.getByTestId('dashboard-widget-recentQueries')).toBeInTheDocument();
      expect(screen.getByTestId('dashboard-widget-pendingApprovals')).toBeInTheDocument();
    });

    it('fails open when the payload carries neither flag (a pre-#926 session)', async () => {
      setRole('ADMIN');
      renderPage();
      await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());

      expect(screen.getByTestId('dashboard-widget-recentApiRequests')).toBeInTheDocument();
      expect(screen.getByTestId('dashboard-widget-myDeployments')).toBeInTheDocument();
      expect(screen.getByTestId('dashboard-widget-myAccessRequests')).toBeInTheDocument();
    });

    it('drops the access-requests widget when the org offers no self-service access requests', async () => {
      setRole('ADMIN', { offers_access_requests: false });
      renderPage();
      await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());

      expect(screen.queryByTestId('dashboard-widget-myAccessRequests')).not.toBeInTheDocument();
      expect(screen.getByTestId('dashboard-widget-recentQueries')).toBeInTheDocument();
    });

    it('keeps the access-requests widget when only erasure requests are switched off', async () => {
      setRole('ADMIN', { offers_erasure_requests: false });
      renderPage();
      await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());

      expect(screen.getByTestId('dashboard-widget-myAccessRequests')).toBeInTheDocument();
    });
  });

  it('shows a sparkline on the open-queries tile when the trends window has activity', async () => {
    // Relative to now, like ActivityHeatmapWidget.test: the default 30-day window is anchored on
    // today (`trendsFiltersForRange`), so a hardcoded date silently ages out of range and the
    // sparkline stops rendering — which is exactly what happened to '2026-08-10'.
    const today = new Date().toISOString().slice(0, 10);
    fetchTrends.mockResolvedValue({
      status_by_day: [{ date: today, status: 'EXECUTED', count: 3 }],
      risk_by_day: [],
    });
    renderPage();
    const openTile = await screen.findByTestId('dashboard-stat-open');
    await waitFor(() =>
      expect(within(openTile).getByTestId('bklit-line-chart')).toBeInTheDocument(),
    );
  });

  it('renders the status breakdown inside the open-queries stat tile', async () => {
    renderPage();
    await waitFor(() => expect(screen.getByTestId('dashboard-stat-open')).toBeInTheDocument());
    const openTile = screen.getByTestId('dashboard-stat-open');
    expect(within(openTile).getByText('4')).toBeInTheDocument();
    expect(within(openTile).getByText('3')).toBeInTheDocument();
  });

  it('hides widgets the role cannot use (ANALYST sees no pending-approvals or anomalies)', async () => {
    setRole('ANALYST');
    renderPage();
    // Wait for the summary to load (a stat card available to ANALYST appears).
    await waitFor(() => expect(screen.getByTestId('dashboard-stat-open')).toBeInTheDocument());
    expect(screen.getByTestId('dashboard-widget-recentQueries')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-suggestions')).toBeInTheDocument();
    expect(screen.queryByTestId('dashboard-widget-pendingApprovals')).not.toBeInTheDocument();
    expect(screen.queryByTestId('dashboard-widget-anomalies')).not.toBeInTheDocument();
    expect(screen.queryByTestId('dashboard-stat-pending')).not.toBeInTheDocument();
    expect(screen.queryByTestId('dashboard-stat-anomalies')).not.toBeInTheDocument();
    // API request read widgets are available to ANALYST; the reviewer-only one is not.
    expect(screen.getByTestId('dashboard-widget-recentApiRequests')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-apiRequestTrends')).toBeInTheDocument();
    expect(screen.queryByTestId('dashboard-widget-pendingApiApprovals')).not.toBeInTheDocument();
    expect(screen.getByTestId('dashboard-stat-openApiRequests')).toBeInTheDocument();
    expect(screen.queryByTestId('dashboard-stat-pendingApiApprovals')).not.toBeInTheDocument();
    // Attestation worklist needs ATTESTATION_REVIEW; the self-scoped lists follow submit rights.
    expect(screen.queryByTestId('dashboard-widget-attestationsDue')).not.toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-myAccessRequests')).toBeInTheDocument();
    expect(screen.getByTestId('dashboard-widget-myRequestGroups')).toBeInTheDocument();
  });

  it('navigates to the reviews queue from the pending-approvals stat tile', async () => {
    renderPage();
    const tile = await screen.findByTestId('dashboard-stat-pending');
    fireEvent.click(tile);
    await waitFor(() => expect(screen.getByTestId('reviews-page')).toBeInTheDocument());
  });

  it('navigates via keyboard from a stat tile', async () => {
    renderPage();
    const tile = await screen.findByTestId('dashboard-stat-open');
    fireEvent.keyDown(tile, { key: 'Enter' });
    await waitFor(() => expect(screen.getByTestId('queries-page')).toBeInTheDocument());
  });

  it('hides a widget from Customize and restores it with Reset layout', async () => {
    renderPage();
    await screen.findByTestId('dashboard-widget-trends');
    fireEvent.click(screen.getByRole('button', { name: /customize/i }));
    const menu = await screen.findByRole('menu');
    fireEvent.click(within(menu).getByText('Query trends'));
    await waitFor(() =>
      expect(screen.queryByTestId('dashboard-widget-trends')).not.toBeInTheDocument(),
    );
    // The menu stays open for further toggles; Reset layout restores the defaults.
    fireEvent.click(within(menu).getByText(/reset layout/i));
    await waitFor(() => expect(screen.getByTestId('dashboard-widget-trends')).toBeInTheDocument());
  });

  it('steps the widget width from the card header and repacks the row', async () => {
    renderPage();
    const trends = await screen.findByTestId('dashboard-widget-trends');
    // Default: two thirds, sharing its row with the risk mix (a third).
    expect(trends).toHaveClass('af-span-8');
    expect(screen.getByTestId('dashboard-widget-riskMix')).toHaveClass('af-span-4');
    fireEvent.click(within(trends).getByLabelText(/resize the query trends widget to full width/i));
    expect(usePreferencesStore.getState().dashboardWidgets.size.trends).toBe('full');
    expect(screen.getByTestId('dashboard-widget-trends')).toHaveClass('af-span-12');
    // Risk mix can no longer share that row: it leads the next one beside the suggestions.
    expect(screen.getByTestId('dashboard-widget-riskMix')).toHaveClass('af-span-4');
  });

  it('widens the last widget of a short row so hiding one leaves no gap', async () => {
    usePreferencesStore.getState().toggleWidgetVisibility('riskMix');
    renderPage();
    // Trends (two thirds) is now followed by suggestions (half), which does not fit beside it.
    expect(await screen.findByTestId('dashboard-widget-trends')).toHaveClass('af-span-12');
  });

  it('lays the eight stat tiles out as two full rows of four', async () => {
    renderPage();
    const first = await screen.findByTestId('dashboard-stat-pending');
    const tiles = [...(first.closest('.af-dashboard-stats')?.children ?? [])];
    expect(tiles).toHaveLength(8);
    for (const tile of tiles) expect(tile).toHaveClass('af-span-3');
    // What is waiting on the viewer leads; their own activity follows.
    expect(tiles.map((el) => el.firstElementChild?.getAttribute('data-testid'))).toEqual([
      'dashboard-stat-pending',
      'dashboard-stat-pendingApiApprovals',
      'dashboard-stat-pendingDeploymentApprovals',
      'dashboard-stat-anomalies',
      'dashboard-stat-open',
      'dashboard-stat-openApiRequests',
      'dashboard-stat-openDeployments',
      'dashboard-stat-suggestions',
    ]);
  });

  it('marks a non-zero approval tile as waiting on the viewer and a zero one as clear', async () => {
    fetchSummary.mockResolvedValue({ ...summary(), open_anomalies_count: 0 });
    renderPage();
    const pending = await screen.findByTestId('dashboard-stat-pending');
    expect(pending).toHaveClass('af-stat-tile--attention');
    expect(within(pending).getByText('Waiting on you')).toBeInTheDocument();
    const anomalies = screen.getByTestId('dashboard-stat-anomalies');
    expect(anomalies).not.toHaveClass('af-stat-tile--attention');
    expect(within(anomalies).getByText('All clear')).toBeInTheDocument();
  });

  it('describes the activity tiles: window total, in progress, and suggestions ready', async () => {
    const day = new Date().toISOString().slice(0, 10);
    fetchTrends.mockResolvedValue({
      status_by_day: [{ date: day, status: 'EXECUTED', count: 1234 }],
      risk_by_day: [],
    });
    fetchSummary.mockResolvedValue({
      ...summary(),
      status_counts: [],
      open_deployments_count: 2,
      open_suggestions_count: 4,
      open_api_requests_count: 0,
    });
    renderPage();
    const open = await screen.findByTestId('dashboard-stat-open');
    // No status breakdown, so the tile falls back to its hint: the window's grouped total.
    expect(await within(open).findByText('Last 30d: 1,234 submitted')).toBeInTheDocument();
    expect(
      within(screen.getByTestId('dashboard-stat-openDeployments')).getByText('In progress'),
    ).toBeInTheDocument();
    expect(
      within(screen.getByTestId('dashboard-stat-suggestions')).getByText('Ready to review'),
    ).toBeInTheDocument();
    // API trends are empty in this fixture and nothing is open.
    expect(
      within(screen.getByTestId('dashboard-stat-openApiRequests')).getByText('Nothing open'),
    ).toBeInTheDocument();
  });

  it('says so when nothing is in progress and no suggestion is waiting', async () => {
    fetchSummary.mockResolvedValue({
      ...summary(),
      open_deployments_count: 0,
      open_suggestions_count: 0,
    });
    renderPage();
    const deployments = await screen.findByTestId('dashboard-stat-openDeployments');
    expect(within(deployments).getByText('Nothing open')).toBeInTheDocument();
    expect(
      within(screen.getByTestId('dashboard-stat-suggestions')).getByText('All clear'),
    ).toBeInTheDocument();
  });

  describe('narrow viewports', () => {
    const original = window.matchMedia;
    const stubWidth = (width: number) => {
      window.matchMedia = ((query: string) => {
        const max = Number(/max-width:\s*(\d+)px/.exec(query)?.[1] ?? 0);
        return {
          matches: max > 0 && width <= max,
          media: query,
          onchange: null,
          addEventListener: () => {},
          removeEventListener: () => {},
          addListener: () => {},
          removeListener: () => {},
          dispatchEvent: () => false,
        };
      }) as unknown as typeof window.matchMedia;
    };
    afterEach(() => {
      window.matchMedia = original;
    });

    it('packs two widgets a row on a tablet and two stat tiles a row', async () => {
      stubWidth(1000);
      renderPage();
      expect(await screen.findByTestId('dashboard-widget-trends')).toHaveClass('af-span-12');
      expect(screen.getByTestId('dashboard-widget-pendingApprovals')).toHaveClass('af-span-6');
      expect(screen.getByTestId('dashboard-widget-riskMix')).toHaveClass('af-span-6');
      const pending = await screen.findByTestId('dashboard-stat-pending');
      expect(pending.parentElement).toHaveClass('af-span-6');
    });

    it('names the resize step by what it does on a tablet and skips the no-op sizes', async () => {
      stubWidth(1000);
      renderPage();
      const riskMix = await screen.findByTestId('dashboard-widget-riskMix');
      // A third and a half are the same column here, so the next step is the full row.
      fireEvent.click(within(riskMix).getByLabelText(/resize the risk mix widget to full width/i));
      expect(usePreferencesStore.getState().dashboardWidgets.size.riskMix).toBe('wide');
      expect(screen.getByTestId('dashboard-widget-riskMix')).toHaveClass('af-span-12');
      expect(
        within(screen.getByTestId('dashboard-widget-riskMix')).getByLabelText(
          /resize the risk mix widget to half width/i,
        ),
      ).toBeInTheDocument();
    });

    it('stacks every widget on a phone and drops the resize control', async () => {
      stubWidth(390);
      renderPage();
      const trends = await screen.findByTestId('dashboard-widget-trends');
      expect(trends).toHaveClass('af-span-12');
      expect(screen.getByTestId('dashboard-widget-riskMix')).toHaveClass('af-span-12');
      expect(within(trends).queryByLabelText(/resize/i)).not.toBeInTheDocument();
    });
  });

  it('toggles the weekly digest opt-in', async () => {
    renderPage();
    const toggle = await screen.findByRole('switch', { name: /weekly email digest/i });
    // Wait for the subscription query to resolve so the switch leaves its loading state.
    await waitFor(() => expect(toggle).not.toHaveClass('ant-switch-loading'));
    fireEvent.click(toggle);
    await waitFor(() => expect(setDigest).toHaveBeenCalledWith(true));
  });

  it('exports the weekly summary as PDF', async () => {
    renderPage();
    const exportBtn = await screen.findByRole('button', { name: /export this week/i });
    fireEvent.click(exportBtn);
    const pdfItem = await screen.findByText(/export as pdf/i);
    fireEvent.click(pdfItem);
    await waitFor(() => expect(exportSummary).toHaveBeenCalledWith('PDF'));
  });

  it('has what the tour points at once the tiles are loaded, not on their skeleton (#1471)', async () => {
    let load = (_value: DashboardSummary) => undefined as void;
    fetchSummary.mockReturnValue(new Promise((resolve) => { load = resolve; }));
    const { container } = renderPage();
    expect(container.querySelector('[aria-busy="true"]')).not.toBeNull();
    expect(container.querySelector('[data-tour="dashboard-tiles"]')).toBeNull();
    load(summary());
    await screen.findByTestId('dashboard-stat-pending');
    const anchors = [...container.querySelectorAll('[data-tour]')];
    expect(anchors.map((el) => el.getAttribute('data-tour')).sort()).toEqual([
      'dashboard-customize',
      'dashboard-tiles',
      'dashboard-widgets',
    ]);
  });

  it('shows an error block with retry when the summary fails', async () => {
    fetchSummary.mockRejectedValue(new Error('boom'));
    renderPage();
    const alerts = await screen.findAllByRole('alert');
    expect(alerts.length).toBeGreaterThan(0);
    expect(screen.queryByTestId('dashboard-stat-pending')).not.toBeInTheDocument();
    fetchSummary.mockResolvedValue(summary());
    const retry = screen.getAllByRole('button', { name: /retry/i });
    expect(retry.length).toBeGreaterThan(0);
    fireEvent.click(retry[0]!);
    await waitFor(() => expect(screen.getByTestId('dashboard-stat-pending')).toBeInTheDocument());
  });
});
