import type { ReactElement } from 'react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { onlineManager, QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import { apiClient } from '@/api/client';
import { ApiConnectorClassificationDerivationPanel } from '@/components/apigov/ApiConnectorClassificationDerivationPanel';
import { ApiConnectorClassificationTab } from '@/components/apigov/ApiConnectorClassificationTab';
import { ApiConnectorDriftTab } from '@/components/apigov/ApiConnectorDriftTab';
import { ApiConnectorMaskingTab } from '@/components/apigov/ApiConnectorMaskingTab';
import { ApiConnectorPermissionsTab } from '@/components/apigov/ApiConnectorPermissionsTab';
import { ApiConnectorRoutingPoliciesTab } from '@/components/apigov/ApiConnectorRoutingPoliciesTab';
import { ApiConnectorVariablesTab } from '@/components/apigov/ApiConnectorVariablesTab';
import { PermissionMatrix } from '@/components/datasources/access/PermissionMatrix';
import { ChangeLedgerTab } from '@/components/datasources/ChangeLedgerTab';
import { ClassificationDerivationPanel } from '@/components/datasources/ClassificationDerivationPanel';
import { ClassificationTab } from '@/components/datasources/ClassificationTab';
import { DataBudgetTab } from '@/components/datasources/DataBudgetTab';
import { DiscoveryTab } from '@/components/datasources/DiscoveryTab';
import { ErDiagramTab } from '@/components/datasources/ErDiagramTab';
import { ExportPolicyTab } from '@/components/datasources/ExportPolicyTab';
import { MaskingTab } from '@/components/datasources/MaskingTab';
import { ReviewersTab } from '@/components/datasources/ReviewersTab';
import { RowLimitTab } from '@/components/datasources/RowLimitTab';
import { RowSecurityTab } from '@/components/datasources/RowSecurityTab';
import { DeploymentMetricsPanel } from '@/components/deployments/DeploymentMetricsPanel';
import { PipelineEnvironmentsTab } from '@/components/deployments/PipelineEnvironmentsTab';
import { PipelineFreezeWindowsTab } from '@/components/deployments/PipelineFreezeWindowsTab';
import { PipelinePermissionsTab } from '@/components/deployments/PipelinePermissionsTab';
import { PipelineRoutingPoliciesTab } from '@/components/deployments/PipelineRoutingPoliciesTab';
import { PipelineVersionsTab } from '@/components/deployments/PipelineVersionsTab';
import { ServiceAccountActivityTab } from '@/components/serviceaccounts/ServiceAccountActivityTab';
import { ServiceAccountKeysTab } from '@/components/serviceaccounts/ServiceAccountKeysTab';
import { ServiceAccountPrincipalsTab } from '@/components/serviceaccounts/ServiceAccountPrincipalsTab';
import { answering, broken, type Answers } from '@/mocks/listReads';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';
import type { ServiceAccount } from '@/types/api';

/** Every list on a settings tab: failed, empty and filtered to nothing. */

const account: ServiceAccount = {
  id: 'sa-1',
  email: 'ci@example.com',
  display_name: 'CI',
  role_name: 'READONLY',
  active: true,
  managed_by: 'UI',
  active_api_key_count: 0,
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
  api_keys: [],
};

const CONTENT = { content: [] };
const PAGE = { content: [], total_elements: 0, total_pages: 0 };
const DERIVATION = { suggested_review_posture: 'NONE', masking_suggestions: [] };
const SCAN_CONFIG = {
  datasource_id: 'x',
  enabled: false,
  sample_size: 100,
  scan_interval_hours: 24,
  ai_classification_enabled: false,
  last_scan_at: null,
  last_scan_error: null,
};

interface SettingsTab {
  name: string;
  tab: ReactElement;
  /** The end of the URL that the list is read from, and what it answers without rows. */
  url: string;
  none: unknown;
  /** The other reads that the tab cannot do without. */
  also?: Answers;
  failed: string;
  empty: string;
  /** The next step that the empty list offers: the button of the tab's header. */
  action?: string;
}

const permissionMatrix = <PermissionMatrix dsId="x" dbType="POSTGRESQL" maxRowsPerQuery={1000} />;

const TABS: SettingsTab[] = [
  { name: 'datasource permissions', tab: permissionMatrix, url: '/permissions', none: CONTENT, also: { '/permissions/groups': CONTENT }, failed: 'Could not load the user permissions', empty: 'No user permissions yet', action: 'Grant access' },
  { name: 'masking', tab: <MaskingTab dsId="x" />, url: '/masking-policies', none: CONTENT, failed: 'Failed to load masking policies', empty: 'No masking policies', action: 'Add policy' },
  { name: 'row security', tab: <RowSecurityTab dsId="x" />, url: '/row-security-policies', none: CONTENT, failed: 'Could not load the row security policies', empty: 'No row security policies', action: 'Add policy' },
  { name: 'row limits', tab: <RowLimitTab dsId="x" />, url: '/row-limit-policies', none: CONTENT, failed: 'Could not load the row-limit policies', empty: 'No row-limit policies', action: 'Add policy' },
  { name: 'export policies', tab: <ExportPolicyTab dsId="x" />, url: '/export-policies', none: CONTENT, failed: 'Could not load the export policies', empty: 'No export policies', action: 'Add policy' },
  { name: 'classification', tab: <ClassificationTab dsId="x" />, url: '/classification-tags', none: CONTENT, also: { '/derivation-preview': DERIVATION }, failed: 'Could not load the classification tags', empty: 'No classification tags', action: 'Add tag' },
  { name: 'data budgets', tab: <DataBudgetTab dsId="x" />, url: '/data-budgets', none: CONTENT, failed: 'Could not load the data budgets', empty: 'No data budgets', action: 'Add budget' },
  { name: 'reviewers', tab: <ReviewersTab dsId="x" hasReviewPlan />, url: '/reviewers', none: { reviewers: [] }, failed: 'Failed to load the reviewers', empty: 'No assigned reviewers', action: 'Add reviewer' },
  { name: 'discovery', tab: <DiscoveryTab dsId="x" />, url: '/discovery/findings', none: PAGE, also: { '/discovery/config': SCAN_CONFIG }, failed: 'Could not load the findings', empty: 'No findings' },
  { name: 'ER diagram', tab: <ErDiagramTab dsId="x" />, url: '/schema', none: { schemas: [] }, failed: 'Failed to load schema', empty: 'No foreign keys found' },
  { name: 'connector permissions', tab: <ApiConnectorPermissionsTab connectorId="x" />, url: '/permissions', none: [], also: { '/permissions/groups': [] }, failed: 'Could not load the user permissions', empty: 'No permissions granted yet' },
  { name: 'connector masking', tab: <ApiConnectorMaskingTab connectorId="x" />, url: '/masking-policies', none: CONTENT, failed: 'Could not load the masking policies', empty: 'No masking policies', action: 'Add policy' },
  { name: 'connector classification', tab: <ApiConnectorClassificationTab connectorId="x" />, url: '/classification-tags', none: CONTENT, also: { '/derivation-preview': DERIVATION }, failed: 'Could not load the classification tags', empty: 'No classification tags', action: 'Add tag' },
  { name: 'connector variables', tab: <ApiConnectorVariablesTab connectorId="x" />, url: '/variables', none: CONTENT, failed: 'Could not load the variables', empty: 'No variables yet', action: 'Add variable' },
  { name: 'connector routing policies', tab: <ApiConnectorRoutingPoliciesTab connectorId="x" onOpenSimulate={() => {}} />, url: '/api-routing-policies', none: [], failed: 'Could not load the routing policies', empty: 'No routing policies', action: 'Add policy' },
  { name: 'connector drift findings', tab: <ApiConnectorDriftTab connectorId="x" onOpenPermissions={() => {}} />, url: '/drift-findings', none: [], also: { '/schemas': [] }, failed: 'Could not load the drift findings', empty: 'No drift findings' },
  { name: 'connector refreshable schemas', tab: <ApiConnectorDriftTab connectorId="x" onOpenPermissions={() => {}} />, url: '/schemas', none: [], also: { '/drift-findings': [] }, failed: 'Could not load the schemas', empty: 'No schema was loaded from a URL, so there is nothing to refresh.' },
  { name: 'pipeline environments', tab: <PipelineEnvironmentsTab pipelineId="x" />, url: '/environments', none: [], failed: 'Could not load the environments', empty: 'No environments yet — CI runs target an environment by name', action: 'Add environment' },
  { name: 'pipeline permissions', tab: <PipelinePermissionsTab pipelineId="x" />, url: '/permissions', none: [], also: { '/permissions/groups': [] }, failed: 'Could not load the user grants', empty: 'No grants yet — the CI identity needs a can-trigger grant to submit deployments' },
  { name: 'pipeline freeze windows', tab: <PipelineFreezeWindowsTab pipelineId="x" />, url: '/deployment-freeze-windows', none: PAGE, failed: 'Could not load the freeze windows', empty: 'No freeze windows', action: 'Add freeze window' },
  { name: 'pipeline routing policies', tab: <PipelineRoutingPoliciesTab pipelineId="x" />, url: '/deployment-routing-policies', none: [], failed: 'Could not load the routing policies', empty: 'No routing policies', action: 'Add policy' },
  { name: 'pipeline versions', tab: <PipelineVersionsTab pipelineId="x" />, url: '/environment-versions', none: [], failed: 'Could not load the deployed versions', empty: 'No environments yet — add one on the Environments tab' },
  { name: 'pipeline metrics', tab: <DeploymentMetricsPanel pipelineId="x" />, url: '/metrics', none: { deployment_frequency: { total: 0, per_day: 0 } }, failed: 'Could not load the deployment metrics', empty: 'No deployments in this period' },
  { name: 'service account activity', tab: <ServiceAccountActivityTab account={account} />, url: '/audit-log', none: PAGE, failed: 'Could not load activity', empty: 'No activity recorded yet.' },
  { name: 'service account principals', tab: <ServiceAccountPrincipalsTab account={account} />, url: '/delegated-principals', none: [], failed: 'Could not load the delegated people', empty: 'No one has delegated to this account.', action: 'Add principal' },
];

const open = (tab: ReactElement) =>
  render(
    <QueryClientProvider
      client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}
    >
      <AntdApp>
        <MemoryRouter>{tab}</MemoryRouter>
      </AntdApp>
    </QueryClientProvider>,
  );

const emptyState = (title: string) =>
  within(screen.getByText(title).closest<HTMLElement>('.af-empty')!);

const realAdapter = apiClient.defaults.adapter;

beforeEach(() => {
  useAuthStore.setState({
    accessToken: 'token',
    user: {
      id: 'u-1',
      email: 'admin@example.com',
      display_name: 'Admin',
      role: 'ADMIN',
      role_id: null,
      permissions: SYSTEM_ROLE_PERMISSIONS.ADMIN,
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: null,
    },
  });
});

afterEach(() => {
  apiClient.defaults.adapter = realAdapter;
  useAuthStore.setState({ user: null, accessToken: null });
});

describe('a settings list that cannot be read, and is then empty', () => {
  it.each(TABS)('$name', async ({ tab, url, none, also, failed, empty, action }) => {
    apiClient.defaults.adapter = broken(url, also);
    open(tab);

    const error = within(await screen.findByTestId('list-load-error'));
    expect(error.getByText(failed)).toBeInTheDocument();
    expect(error.getByText('database is on fire')).toBeInTheDocument();
    expect(screen.queryByText(empty)).toBeNull();

    apiClient.defaults.adapter = answering({ [url]: none, ...also });
    fireEvent.click(error.getByRole('button', { name: /Retry/ }));
    await screen.findByText(empty);
    expect(screen.queryByTestId('list-load-error')).toBeNull();

    const shown = emptyState(empty);
    if (action) {
      expect(shown.getByText(action)).toBeInTheDocument();
    } else {
      expect(shown.queryByRole('button')).toBeNull();
    }
  });
});

describe('a settings list whose first read waits for the network', () => {
  afterEach(() => onlineManager.setOnline(true));

  it.each(TABS)('$name is not called empty', async ({ tab, url, none, also, empty }) => {
    apiClient.defaults.adapter = answering({ [url]: none, ...also });
    onlineManager.setOnline(false);
    open(tab);
    await waitFor(() => expect(document.querySelector('.af-list-loading')).not.toBeNull());
    expect(screen.queryByText(empty)).toBeNull();
  });
});

describe('the next step from an empty settings list', () => {
  it.each(TABS.filter((list) => list.action))(
    '$name opens the form that the header button opens',
    async ({ tab, url, none, also, empty, action }) => {
      apiClient.defaults.adapter = answering({ [url]: none, ...also });
      open(tab);
      await screen.findByText(empty);
      expect(screen.queryByRole('dialog')).toBeNull();
      fireEvent.click(emptyState(empty).getByText(action!));
      expect(await screen.findByRole('dialog')).toBeInTheDocument();
    },
  );

  it('issues the first key of a service account', async () => {
    open(<ServiceAccountKeysTab account={account} />);
    fireEvent.click(emptyState('No API keys yet.').getByText('Issue key'));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
  });
});

describe('group grants that cannot be read', () => {
  it.each([
    ['datasource', permissionMatrix, CONTENT],
    ['connector', <ApiConnectorPermissionsTab key="c" connectorId="x" />, []],
    ['pipeline', <PipelinePermissionsTab key="p" pipelineId="x" />, []],
  ])('are not left out of the %s permissions', async (_name, tab, none) => {
    apiClient.defaults.adapter = broken('/permissions/groups', { '/permissions': none });
    open(tab);

    const error = within(await screen.findByTestId('list-load-error'));
    expect(error.getByText('Could not load the group grants')).toBeInTheDocument();
    expect(error.getByText('database is on fire')).toBeInTheDocument();

    apiClient.defaults.adapter = answering({ '/permissions/groups': none, '/permissions': none });
    fireEvent.click(error.getByRole('button', { name: /Retry/ }));
    await waitFor(() => expect(screen.queryByTestId('list-load-error')).toBeNull());
  });
});

describe('settings that cannot be read', () => {
  it.each([
    ['discovery', <DiscoveryTab key="d" dsId="x" />, '/discovery/config', { '/discovery/findings': PAGE }, 'Could not load the scan settings'],
    ['the change ledger', <ChangeLedgerTab key="l" dsId="x" />, '/change-ledger', {}, 'Could not load the change ledger settings'],
    ['derived handling of a datasource', <ClassificationDerivationPanel key="c" dsId="x" />, '/derivation-preview', {}, 'Could not load the derived handling'],
    ['derived handling of a connector', <ApiConnectorClassificationDerivationPanel key="a" connectorId="x" />, '/derivation-preview', {}, 'Could not load the derived handling'],
  ])('%s', async (_name, tab, url, also, failed) => {
    const reads: string[] = [];
    const failing = broken(url, also);
    apiClient.defaults.adapter = (config) => {
      if (config.url?.endsWith(url)) reads.push(config.url);
      return failing(config);
    };
    open(tab);

    expect(await screen.findByText(failed)).toBeInTheDocument();
    expect(screen.getByText('database is on fire')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Retry/ }));
    await waitFor(() => expect(reads).toHaveLength(2));
  });
});

describe('a settings list whose filter matches nothing', () => {
  const choose = {
    discovery: () => fireEvent.click(screen.getByText('Dismissed')),
    'connector drift findings': async () => {
      fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Finding status' }));
      fireEvent.click(await screen.findByTitle('Dismissed'));
    },
  };

  it.each(['discovery', 'connector drift findings'] as const)('%s', async (name) => {
    const { tab, url, none, also, empty } = TABS.find((list) => list.name === name)!;
    apiClient.defaults.adapter = answering({ [url]: none, ...also });
    open(tab);
    await screen.findByText(empty);

    await choose[name]();
    expect(await screen.findByText('No matches')).toBeInTheDocument();
    expect(screen.queryByText(empty)).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(await screen.findByText(empty)).toBeInTheDocument();
    expect(screen.queryByText('No matches')).toBeNull();
  });
});
