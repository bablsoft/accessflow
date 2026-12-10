import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import type { QueryDryRunResult } from '@/types/api';
import { DryRunPanel } from './DryRunPanel';

describe('DryRunPanel', () => {
  it('shows the empty prompt when there is no result', () => {
    render(<DryRunPanel running={false} result={null} />);
    expect(screen.getByText(/run a dry run to preview/i)).toBeInTheDocument();
  });

  it('renders the localized unsupported reason for engines without a plan', () => {
    const result: QueryDryRunResult = {
      supported: false,
      engine_id: 'redis',
      unsupported_reason: 'Dry-run is not supported for the redis engine',
      duration_ms: 0,
    };
    render(<DryRunPanel running={false} result={result} />);
    expect(screen.getByText(/not supported for the redis engine/i)).toBeInTheDocument();
  });

  it('renders the estimated impact and plan tree for a supported result', () => {
    const result: QueryDryRunResult = {
      supported: true,
      engine_id: 'postgresql',
      query_type: 'SELECT',
      estimated_rows: 1000,
      plan: { operation: 'Seq Scan', target: 'users', estimated_rows: 1000, children: [] },
      duration_ms: 12,
    };
    render(<DryRunPanel running={false} result={result} />);
    expect(screen.getByText('Seq Scan')).toBeInTheDocument();
    expect(screen.getByText('1,000')).toBeInTheDocument();
  });

  it('renders the estimated-bytes row when the engine reports a scan estimate', () => {
    const result: QueryDryRunResult = {
      supported: true,
      engine_id: 'bigquery',
      query_type: 'SELECT',
      estimated_rows: null,
      estimated_bytes_scanned: 10_500_000,
      plan: null,
      duration_ms: 4,
    };
    render(<DryRunPanel running={false} result={result} />);
    expect(screen.getByText(/estimated bytes scanned/i)).toBeInTheDocument();
    expect(screen.getByText('10.5 MB')).toBeInTheDocument();
  });

  it('omits the estimated-bytes row when the engine reports none', () => {
    const result: QueryDryRunResult = {
      supported: true,
      engine_id: 'postgresql',
      query_type: 'SELECT',
      estimated_rows: 1000,
      estimated_bytes_scanned: null,
      plan: { operation: 'Seq Scan', target: 'users', estimated_rows: 1000, children: [] },
      duration_ms: 12,
    };
    render(<DryRunPanel running={false} result={result} />);
    expect(screen.queryByText(/estimated bytes scanned/i)).not.toBeInTheDocument();
  });

  it('falls back to the raw plan when no structured plan is present', () => {
    const result: QueryDryRunResult = {
      supported: true,
      engine_id: 'elasticsearch',
      query_type: 'SELECT',
      plan: null,
      raw_plan: 'user.email:acme',
      duration_ms: 3,
    };
    render(<DryRunPanel running={false} result={result} />);
    expect(screen.getByText('user.email:acme')).toBeInTheDocument();
  });

  const mysqlResult: QueryDryRunResult = {
    supported: true,
    engine_id: 'mysql',
    query_type: 'SELECT',
    estimated_rows: 40,
    plan: {
      operation: 'query_block',
      children: [
        { operation: 'range', target: 'orders', attributes: { key: 'idx_created' }, children: [] },
      ],
    },
    raw_plan: '{"query_block":{}}',
    plan_table: {
      columns: ['id', 'select_type', 'Extra'],
      rows: [['1', 'SIMPLE', 'Using index condition']],
    },
    duration_ms: 3,
  };

  it('switches between the plan tree and the native table when the engine returns both', () => {
    render(<DryRunPanel running={false} result={mysqlResult} />);

    expect(screen.getByRole('tree', { name: 'Execution plan' })).toBeInTheDocument();
    expect(screen.getByText('idx_created')).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('Table'));

    expect(screen.getByRole('table', { name: 'Native execution plan table' })).toBeInTheDocument();
    expect(screen.getByText('Using index condition')).toBeInTheDocument();
    expect(screen.queryByRole('tree')).not.toBeInTheDocument();
  });

  it('keeps the raw plan behind a disclosure when a tree is shown', () => {
    render(<DryRunPanel running={false} result={mysqlResult} />);

    const summary = screen.getByText('Raw plan');
    expect(summary.closest('details')).not.toHaveAttribute('open');
    expect(screen.getByText('{"query_block":{}}')).toBeInTheDocument();
  });

  it('shows the native table without a switch when there is no tree', () => {
    render(<DryRunPanel running={false} result={{ ...mysqlResult, plan: null }} />);

    expect(screen.getByRole('table')).toBeInTheDocument();
    expect(screen.queryByText('Tree')).not.toBeInTheDocument();
    // the engine's raw output stays reachable when the tree could not be built
    expect(screen.getByText('Raw plan')).toBeInTheDocument();
    expect(screen.getByText('{"query_block":{}}')).toBeInTheDocument();
  });

  it('ignores an empty native table', () => {
    render(
      <DryRunPanel
        running={false}
        result={{ ...mysqlResult, plan_table: { columns: ['id'], rows: [] } }}
      />,
    );

    expect(screen.getByRole('tree')).toBeInTheDocument();
    expect(screen.queryByText('Table')).not.toBeInTheDocument();
  });

  it('opens the native table in a full-width drawer on request', () => {
    render(<DryRunPanel running={false} result={mysqlResult} />);
    fireEvent.click(screen.getByText('Table'));
    expect(screen.getAllByRole('table')).toHaveLength(1);

    fireEvent.click(screen.getByRole('button', { name: 'Expand table' }));

    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getAllByRole('table')).toHaveLength(2);
  });
});
