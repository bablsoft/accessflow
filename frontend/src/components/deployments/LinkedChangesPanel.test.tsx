import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import type { DeploymentLinkedQuery } from '@/types/api';
import { LinkedChangesPanel } from './LinkedChangesPanel';

const link = (overrides: Partial<DeploymentLinkedQuery>): DeploymentLinkedQuery => ({
  query_request_id: 'aaaaaaaa-0000-0000-0000-000000000000',
  sequence_order: 0,
  status: 'APPROVED',
  query_type: 'DDL',
  datasource_id: 'ds-1',
  datasource_name: 'orders-db',
  ...overrides,
});

const renderPanel = (links: DeploymentLinkedQuery[], gated = true) =>
  render(
    <MemoryRouter>
      <LinkedChangesPanel links={links} gated={gated} />
    </MemoryRouter>,
  );

describe('LinkedChangesPanel', () => {
  it('renders nothing for a deployment without links', () => {
    const { container } = renderPanel([]);
    expect(container).toBeEmptyDOMElement();
  });

  it('lists links in sequence order with type, datasource, status and a query link', () => {
    renderPanel([
      link({ query_request_id: 'bbbbbbbb-1111', sequence_order: 1, status: 'EXECUTED' }),
      link({ query_request_id: 'aaaaaaaa-2222', sequence_order: 0 }),
    ]);

    const rows = screen.getAllByRole('row').slice(1);
    expect(rows).toHaveLength(2);
    expect(within(rows[0]!).getByText('1')).toBeInTheDocument();
    expect(within(rows[0]!).getByText('Approved')).toBeInTheDocument();
    expect(within(rows[0]!).getByText('orders-db')).toBeInTheDocument();
    expect(within(rows[0]!).getByRole('link')).toHaveAttribute('href', '/queries/aaaaaaaa-2222');
    expect(within(rows[1]!).getByText('Executed')).toBeInTheDocument();
    expect(screen.getByTestId('linked-changes-ready')).toHaveTextContent('2 of 2 ready');
    expect(screen.queryByTestId('linked-changes-pending')).not.toBeInTheDocument();
    expect(screen.queryByTestId('linked-changes-blocked')).not.toBeInTheDocument();
  });

  it('separates links still in review from links that can never become ready', () => {
    renderPanel([
      link({ query_request_id: 'aaaaaaaa-1', sequence_order: 0 }),
      link({
        query_request_id: 'cccccccc-2',
        sequence_order: 1,
        status: undefined,
        query_type: undefined,
        datasource_id: undefined,
        datasource_name: undefined,
      }),
      link({ query_request_id: 'dddddddd-3', sequence_order: 2, status: 'PENDING_REVIEW' }),
    ]);

    expect(screen.getByTestId('linked-changes-ready')).toHaveTextContent('1 of 3 ready');
    expect(screen.getByText('No longer exists')).toBeInTheDocument();
    expect(screen.getByTestId('linked-changes-pending')).toHaveTextContent('Not ready yet: dddddddd.');
    expect(screen.getByTestId('linked-changes-blocked')).toHaveTextContent(
      'Can never become ready: cccccccc',
    );
    // A query that no longer exists has nothing to open.
    expect(screen.getAllByRole('link')).toHaveLength(2);
  });

  it('drops the gate notes once the deployment is past the gate', () => {
    renderPanel(
      [
        link({ status: 'FAILED' }),
        link({ query_request_id: 'b-2', sequence_order: 1, status: 'PENDING_REVIEW' }),
      ],
      false,
    );

    expect(screen.getByTestId('linked-changes-ready')).toHaveTextContent('0 of 2 ready');
    expect(screen.queryByTestId('linked-changes-pending')).not.toBeInTheDocument();
    expect(screen.queryByTestId('linked-changes-blocked')).not.toBeInTheDocument();
  });
});
