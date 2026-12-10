import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import type { QueryPlanNode } from '@/types/api';
import { PlanTree } from './PlanTree';

const plan: QueryPlanNode = {
  operation: 'Nested Loop',
  estimated_rows: 150,
  estimated_cost: 25.5,
  children: [
    {
      operation: 'Seq Scan',
      target: 'users',
      estimated_rows: 100,
      estimated_cost: 12.5,
      detail: '(age > 21)',
      children: [],
    },
    { operation: 'Index Scan', target: 'orders_idx', estimated_rows: 5, children: [] },
  ],
};

describe('PlanTree', () => {
  it('renders every operation and target as tree items', () => {
    render(<PlanTree plan={plan} />);
    expect(screen.getByText('Nested Loop')).toBeInTheDocument();
    expect(screen.getByText('Seq Scan')).toBeInTheDocument();
    expect(screen.getByText('Index Scan')).toBeInTheDocument();
    expect(screen.getByText('users')).toBeInTheDocument();
    expect(screen.getByText('orders_idx')).toBeInTheDocument();
    expect(screen.getAllByRole('treeitem')).toHaveLength(3);
  });

  it('renders estimated-row and cost badges and the filter detail', () => {
    render(<PlanTree plan={plan} />);
    expect(screen.getByText('≈ 100 rows')).toBeInTheDocument();
    expect(screen.getByText('cost 25.5')).toBeInTheDocument();
    expect(screen.getByText('(age > 21)')).toBeInTheDocument();
  });

  it('marks tree depth via aria-level', () => {
    render(<PlanTree plan={plan} />);
    const items = screen.getAllByRole('treeitem');
    expect(items[0]).toHaveAttribute('aria-level', '1');
    expect(items[1]).toHaveAttribute('aria-level', '2');
  });

  it('lists each node\'s native plan attributes and lets the reader hide them', () => {
    const detailed: QueryPlanNode = {
      operation: 'query_block',
      children: [
        {
          operation: 'ref',
          target: 'orders',
          attributes: { possible_keys: 'idx_a, idx_b', key: 'idx_a', filtered: '30.00' },
          children: [],
        },
      ],
    };
    render(<PlanTree plan={detailed} />);

    expect(screen.getByText('possible_keys')).toBeInTheDocument();
    expect(screen.getByText('idx_a, idx_b')).toBeInTheDocument();
    expect(screen.getByText('filtered')).toBeInTheDocument();

    const toggle = screen.getByRole('button', { name: 'Hide details' });
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    fireEvent.click(toggle);

    expect(screen.queryByText('possible_keys')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Show details' })).toHaveAttribute(
      'aria-expanded',
      'false',
    );
    expect(screen.getAllByRole('treeitem')).toHaveLength(2);
  });

  it('offers no details toggle for a plan without attributes', () => {
    render(<PlanTree plan={{ ...plan, attributes: null }} />);
    expect(screen.queryByRole('button', { name: /details/i })).not.toBeInTheDocument();
  });
});
