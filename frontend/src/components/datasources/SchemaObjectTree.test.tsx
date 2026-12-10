import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { I18nextProvider } from 'react-i18next';
import i18n from '@/i18n';
import { SchemaObjectTree } from './SchemaObjectTree';
import type { SchemaNamespace } from '@/types/api';

const schemas: SchemaNamespace[] = [
  {
    name: 'public',
    tables: [
      {
        name: 'users',
        columns: [
          { name: 'id', type: 'uuid', nullable: false, primary_key: true },
          { name: 'email', type: 'varchar', nullable: false, primary_key: false },
        ],
        foreign_keys: [],
      },
      {
        name: 'orders',
        columns: [{ name: 'total', type: 'numeric', nullable: false, primary_key: false }],
        foreign_keys: [],
      },
    ],
  },
];

function renderTree(onPreview = vi.fn()) {
  render(
    <I18nextProvider i18n={i18n}>
      <SchemaObjectTree schemas={schemas} onPreview={onPreview} />
    </I18nextProvider>,
  );
  return onPreview;
}

describe('SchemaObjectTree', () => {
  it('lists all tables when unfiltered', () => {
    renderTree();
    expect(screen.getByText('users')).toBeInTheDocument();
    expect(screen.getByText('orders')).toBeInTheDocument();
  });

  it('exposes each table toggle with the table name as its exact accessible name', () => {
    // The visible column-count badge must not leak into the button's accessible name —
    // selectors (and the e2e spec) rely on { name: tableName, exact: true }.
    renderTree();
    // RTL matches a string `name` exactly, so this fails if the count badge leaks into the name.
    expect(screen.getByRole('button', { name: 'users' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'orders' })).toBeInTheDocument();
  });

  it('carries the full name as a title on every truncatable row', () => {
    // Names ellipsise in a narrow panel, so the title is the only place the whole name shows.
    renderTree();
    expect(screen.getByRole('button', { name: 'users' })).toHaveAttribute('title', 'users');
    expect(screen.getByText('public')).toHaveAttribute('title', 'public');
    fireEvent.click(screen.getByRole('button', { name: 'users' }));
    expect(screen.getByText('email').parentElement).toHaveAttribute('title', 'email · varchar');
  });

  it('filters tables by a column-name query across the hierarchy', () => {
    renderTree();
    fireEvent.change(screen.getByPlaceholderText(/filter/i), { target: { value: 'email' } });
    expect(screen.getByText('users')).toBeInTheDocument();
    expect(screen.queryByText('orders')).not.toBeInTheDocument();
  });

  it('shows an empty message when nothing matches', () => {
    renderTree();
    fireEvent.change(screen.getByPlaceholderText(/filter/i), { target: { value: 'zzz' } });
    expect(screen.queryByText('users')).not.toBeInTheDocument();
    expect(screen.getByText(/no objects match/i)).toBeInTheDocument();
  });

  it('invokes onPreview with the schema and table when the preview action is clicked', () => {
    const onPreview = renderTree();
    const previewButtons = screen.getAllByRole('button', { name: /preview data/i });
    fireEvent.click(previewButtons[0]!);
    expect(onPreview).toHaveBeenCalledWith('public', 'users');
  });
});
