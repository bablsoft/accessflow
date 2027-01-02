import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import type { SchemaNamespace } from '@/types/api';
import { ErDiagram } from './ErDiagram';

const column = (name: string, primary_key = false) => ({
  name,
  type: 'uuid',
  nullable: false,
  primary_key,
});
const schemas: SchemaNamespace[] = [
  {
    name: 'public',
    tables: [
      { name: 'users', columns: [column('id', true)], foreign_keys: [] },
      {
        name: 'orders',
        columns: [column('id', true), column('user_id')],
        foreign_keys: [{ from_column: 'user_id', to_table: 'users', to_column: 'id' }],
      },
    ],
  },
];

/** React Flow hides the tables until it has measured them, which jsdom cannot do. */
const table = (name: string) => screen.getByTitle(`public.${name}`);

describe('ErDiagram', () => {
  it('makes the name of each table a toggle button, its only tab stop', () => {
    const { container } = render(<ErDiagram schemas={schemas} />);
    const users = table('users');
    const orders = table('orders');
    expect(users.tagName).toBe('BUTTON');
    expect(users).toHaveAttribute('aria-pressed', 'false');
    expect(container.querySelectorAll('.react-flow__node[tabindex]')).toHaveLength(0);

    fireEvent.click(users);
    expect(users).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(orders);
    expect(users).toHaveAttribute('aria-pressed', 'false');
    expect(orders).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(orders);
    expect(orders).toHaveAttribute('aria-pressed', 'false');
  });

  it('selects a table by a click anywhere on it', () => {
    render(<ErDiagram schemas={schemas} />);
    fireEvent.click(screen.getByText('user_id'));
    expect(table('orders')).toHaveAttribute('aria-pressed', 'true');
  });
});
