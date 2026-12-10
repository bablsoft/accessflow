import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import '@/i18n';
import { PlanTable } from './PlanTable';

describe('PlanTable', () => {
  it('renders the engine\'s columns verbatim and one row per plan row', () => {
    render(
      <PlanTable
        table={{
          columns: ['id', 'select_type', 'key', 'Extra'],
          rows: [
            ['1', 'PRIMARY', 'idx_created', 'Using where; Using filesort'],
            ['2', 'SUBQUERY', null, 'Using index'],
          ],
        }}
      />,
    );

    const table = screen.getByRole('table', { name: 'Native execution plan table' });
    expect(
      within(table)
        .getAllByRole('columnheader')
        .map((header) => header.textContent),
    ).toEqual(['id', 'select_type', 'key', 'Extra']);
    expect(within(table).getAllByRole('row')).toHaveLength(3);
    expect(within(table).getByText('Using where; Using filesort')).toBeInTheDocument();
  });

  it('marks a NULL cell, including one the server left off the end of a row', () => {
    render(<PlanTable table={{ columns: ['id', 'key', 'ref'], rows: [['1', null]] }} />);

    expect(screen.getAllByText('NULL')).toHaveLength(2);
  });
});
