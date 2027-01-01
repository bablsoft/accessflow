import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { Datasource } from '@/types/api';
import '@/i18n';

const shortcuts = vi.hoisted(() => ({
  ready: true,
  favorites: [] as string[],
  recent: [] as string[],
  isFavorite: (id: string): boolean => shortcuts.favorites.includes(id),
  toggleFavorite: vi.fn(),
  recordUse: vi.fn(),
}));
vi.mock('@/hooks/useDatasourceShortcuts', () => ({ useDatasourceShortcuts: () => shortcuts }));

vi.mock('@/hooks/useSchemaIntrospect', () => ({
  useSchemaIntrospect: () => ({ data: { schemas: [] }, isLoading: false, isError: false }),
}));

vi.mock('@/components/datasources/SampleDataDrawer', () => ({
  SampleDataDrawer: () => null,
}));

const { SchemaTree } = await import('./SchemaTree');

const ds = {
  id: '3b1c2d4e-0000-4000-8000-000000000001',
  name: 'Production',
  db_type: 'POSTGRESQL',
  host: 'db.internal',
  port: 5432,
} as Datasource;

function renderTree(showRequestAccess?: boolean) {
  return render(
    <MemoryRouter>
      <SchemaTree
        ds={ds}
        datasources={[ds]}
        onChangeDs={() => {}}
        showRequestAccess={showRequestAccess}
      />
    </MemoryRouter>,
  );
}

describe('SchemaTree — request access link (#1450)', () => {
  it('links to the request form for the selected datasource', () => {
    renderTree(true);
    const link = screen.getByRole('link', { name: 'Missing a table? Request access' });
    expect(link).toHaveAttribute('href', `/access-requests?datasource_id=${ds.id}&reason=browse`);
  });

  it('shows no link unless the host asks for it', () => {
    renderTree();
    expect(screen.queryByRole('link', { name: /Request access/ })).not.toBeInTheDocument();
  });
});

it('labels the datasource picker and groups its options (#1499)', () => {
  shortcuts.favorites = [ds.id];
  renderTree();
  const combobox = screen.getByRole('combobox', { name: 'Datasource' });
  expect(screen.getByRole('button', { name: 'Remove Production from favourites' })).toBeVisible();
  fireEvent.mouseDown(combobox);
  expect(screen.getByText('Favourites')).toBeInTheDocument();
  shortcuts.favorites = [];
});

it('is what the first step of the editor tour points at (#1472)', () => {
  const { container } = renderTree();
  expect(container.firstElementChild).toHaveAttribute('data-tour', 'editor-schema');
});
