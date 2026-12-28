import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';

const listDatasources = vi.fn();
vi.mock('@/api/datasources', () => ({
  listDatasources: (...args: unknown[]) => listDatasources(...args),
  datasourceKeys: { list: (filters: unknown) => ['datasources', 'list', filters] as const },
}));

const { StartFromExisting } = await import('../StartFromExisting');

const LABEL = 'Copy an existing datasource';
const PAGE = {
  content: [
    { id: 'ds-1', name: 'Orders', db_type: 'POSTGRESQL', active: false },
    { id: 'ds-2', name: 'Billing', db_type: 'MYSQL', active: true },
  ],
  total_elements: 2,
};

function renderPicker() {
  const onSelect = vi.fn();
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { container } = render(
    <QueryClientProvider client={client}>
      <StartFromExisting onSelect={onSelect} />
    </QueryClientProvider>,
  );
  return { onSelect, container, client };
}

describe('StartFromExisting', () => {
  beforeEach(() => {
    listDatasources.mockReset();
  });

  it('finds a datasource by name and reports its id', async () => {
    listDatasources.mockResolvedValue(PAGE);
    const { onSelect } = renderPicker();
    const input = await screen.findByLabelText(LABEL);
    expect(listDatasources).toHaveBeenCalledWith({ size: 100 });
    expect(screen.queryByText(/Only the first/)).toBeNull();

    fireEvent.mouseDown(input);
    fireEvent.change(input, { target: { value: 'bill' } });
    const options = () =>
      [...document.querySelectorAll('.ant-select-item-option')].map((node) => node.textContent);
    await waitFor(() => expect(options()).toEqual(['Billing · MySQL']));
    fireEvent.click(document.querySelector('.ant-select-item-option')!);
    expect(onSelect).toHaveBeenCalledExactlyOnceWith('ds-2');
  });

  it('marks an inactive datasource', async () => {
    listDatasources.mockResolvedValue(PAGE);
    renderPicker();
    fireEvent.mouseDown(await screen.findByLabelText(LABEL));
    await waitFor(() =>
      expect(document.querySelector('.ant-select-item-option')?.textContent).toBe(
        'Orders · PostgreSQL · inactive',
      ),
    );
  });

  it('is not there when the organization has no datasource', async () => {
    listDatasources.mockResolvedValue({ content: [], total_elements: 0 });
    const { container, client } = renderPicker();
    // It is also empty while loading, so wait for the answer first.
    await waitFor(() =>
      expect(client.getQueryState(['datasources', 'list', { size: 100 }])?.status).toBe('success'),
    );
    await act(async () => undefined);
    expect(container).toBeEmptyDOMElement();
  });

  it('says so when the list is longer than one page', async () => {
    listDatasources.mockResolvedValue({ ...PAGE, total_elements: 140 });
    renderPicker();
    expect(await screen.findByText(/Only the first 2 datasources are listed/)).toBeInTheDocument();
  });

  it('reports a failed load and loads again on request', async () => {
    listDatasources.mockRejectedValueOnce(new Error('down')).mockResolvedValueOnce(PAGE);
    renderPicker();
    expect(await screen.findByText('Failed to load datasources')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByLabelText(LABEL)).toBeInTheDocument();
  });
});
