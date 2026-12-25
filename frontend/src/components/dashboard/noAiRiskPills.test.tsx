import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { ReactNode } from 'react';
import '@/i18n';
import { PendingApprovalsWidget } from './PendingApprovalsWidget';
import { PendingApiApprovalsWidget } from './PendingApiApprovalsWidget';
import { PendingDeploymentApprovalsWidget } from './PendingDeploymentApprovalsWidget';
import { RecentQueriesWidget } from './RecentQueriesWidget';
import { RecentApiRequestsWidget } from './RecentApiRequestsWidget';
import type {
  DashboardPendingApiApproval,
  DashboardPendingApproval,
  DashboardPendingDeploymentApproval,
  DashboardRecentApiRequest,
  DashboardRecentQuery,
} from '@/types/api';

// The server omits null fields, so an item without an analysis carries no risk fields at all.
const query = {
  id: 'q-1',
  query_request_id: 'q-1',
  datasource_name: 'orders',
  query_type: 'UPDATE',
  status: 'PENDING_REVIEW',
  created_at: '2026-12-01T10:00:00Z',
};
const api = {
  id: 'a-1',
  api_request_id: 'a-1',
  connector_name: 'Payments',
  verb: 'GET',
  request_path: '/orders',
  status: 'PENDING_REVIEW',
  created_at: '2026-12-01T10:00:00Z',
};
const deployment = {
  deployment_request_id: 'd-1',
  pipeline_name: 'Checkout',
  environment_name: 'prod',
  version: '1.0.0',
  created_at: '2026-12-01T10:00:00Z',
};
const risk = { ai_risk_level: 'LOW', ai_risk_score: 7 };

const widgets: Array<[string, (extra: object) => ReactNode]> = [
  [
    'pending queries',
    (x) => (
      <PendingApprovalsWidget
        items={[{ ...query, ...x } as unknown as DashboardPendingApproval]}
        loading={false}
      />
    ),
  ],
  [
    'pending API requests',
    (x) => (
      <PendingApiApprovalsWidget
        items={[{ ...api, ...x } as unknown as DashboardPendingApiApproval]}
        loading={false}
      />
    ),
  ],
  [
    'pending deployments',
    (x) => (
      <PendingDeploymentApprovalsWidget
        items={[{ ...deployment, ...x } as unknown as DashboardPendingDeploymentApproval]}
        loading={false}
      />
    ),
  ],
  [
    'recent queries',
    (x) => (
      <RecentQueriesWidget
        items={[{ ...query, ...x } as unknown as DashboardRecentQuery]}
        loading={false}
      />
    ),
  ],
  [
    'recent API requests',
    (x) => (
      <RecentApiRequestsWidget
        items={[{ ...api, ...x } as unknown as DashboardRecentApiRequest]}
        loading={false}
      />
    ),
  ],
];

describe('dashboard risk pills without AI (#580)', () => {
  it.each(widgets)('%s: an item without an analysis is not shown as low risk', (_name, widget) => {
    render(<MemoryRouter>{widget({})}</MemoryRouter>);

    expect(screen.getByText('AI N/A')).toBeInTheDocument();
    expect(screen.queryByText(/^Low/i)).toBeNull();
  });

  it.each(widgets)('%s: an analysed item keeps its level and score', (_name, widget) => {
    render(<MemoryRouter>{widget(risk)}</MemoryRouter>);

    expect(screen.getByText(/^Low · 7$/i)).toBeInTheDocument();
    expect(screen.queryByText('AI N/A')).toBeNull();
  });
});
