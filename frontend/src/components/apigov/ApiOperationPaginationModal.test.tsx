import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp } from 'antd';
import { AxiosError, type AxiosResponse } from 'axios';
import '@/i18n';
import type { ApiOperation } from '@/types/api';

const mocks = vi.hoisted(() => ({
  putOperationPagination: vi.fn(),
  deleteOperationPagination: vi.fn(),
}));
vi.mock('@/api/apiConnectors', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiConnectors')>('@/api/apiConnectors');
  return { ...actual, ...mocks };
});

const { ApiOperationPaginationModal } = await import('./ApiOperationPaginationModal');

const operation: ApiOperation = {
  operation_id: 'GET /users',
  verb: 'GET',
  path: '/users',
  summary: null,
  write: false,
} as ApiOperation;

function renderModal(op: ApiOperation = operation) {
  const onClose = vi.fn();
  render(
    <QueryClientProvider client={new QueryClient()}>
      <AntdApp>
        <ApiOperationPaginationModal connectorId="c-1" operation={op} onClose={onClose} />
      </AntdApp>
    </QueryClientProvider>,
  );
  return onClose;
}

async function chooseStrategy(label: string) {
  fireEvent.mouseDown(screen.getByLabelText('Strategy'));
  const options = await screen.findAllByText(label);
  fireEvent.click(options[options.length - 1]!);
}

const type = (label: string, value: string) =>
  fireEvent.change(screen.getByLabelText(label), { target: { value } });

describe('ApiOperationPaginationModal (#981)', () => {
  beforeEach(() => {
    mocks.putOperationPagination.mockReset().mockResolvedValue({ id: 'p-1' });
    mocks.deleteOperationPagination.mockReset().mockResolvedValue(undefined);
  });

  it('saves a cursor config', async () => {
    const onClose = renderModal();
    await chooseStrategy('Cursor');
    await screen.findByLabelText('Cursor path');
    type('Cursor path', 'meta.next');
    type('Cursor parameter', 'cursor');
    type('Items path', 'data');
    fireEvent.click(screen.getByText('Save'));
    await waitFor(() =>
      expect(mocks.putOperationPagination).toHaveBeenCalledWith('c-1', 'GET /users', {
        strategy: 'CURSOR',
        cursor_path: 'meta.next',
        cursor_param: 'cursor',
        items_path: 'data',
      }),
    );
    await waitFor(() => expect(onClose).toHaveBeenCalled());
  });

  it('refuses a JSONPath expression and missing fields', async () => {
    renderModal();
    await chooseStrategy('Cursor');
    await screen.findByLabelText('Cursor path');
    type('Cursor path', '$.meta.next');
    fireEvent.click(screen.getByText('Save'));
    expect(await screen.findByText(/Use a dot path such as data.items/)).toBeInTheDocument();
    expect(await screen.findByText('This field is required')).toBeInTheDocument();
    expect(mocks.putOperationPagination).not.toHaveBeenCalled();
  });

  it('refuses an offset config with equal parameters or a page size out of range', async () => {
    renderModal();
    await chooseStrategy('Offset and limit');
    await screen.findByLabelText('Offset parameter');
    type('Offset parameter', 'page');
    type('Limit parameter', 'page');
    type('Page size', '1001');
    fireEvent.click(screen.getByText('Save'));
    expect(await screen.findByText('The offset and limit parameters must differ')).toBeInTheDocument();
    expect(await screen.findByText('Enter a page size from 1 to 1000')).toBeInTheDocument();
    expect(mocks.putOperationPagination).not.toHaveBeenCalled();
  });

  it('prefills the connector default and says that saving overrides it', () => {
    renderModal({
      ...operation,
      pagination_source: 'CONNECTOR',
      pagination: { strategy: 'CURSOR', cursor_path: 'next', cursor_param: 'after' },
    });
    expect(screen.getByLabelText('Cursor path')).toHaveValue('next');
    expect(screen.getByText(/uses the connector default/)).toBeInTheDocument();
    expect(screen.queryByText('Remove')).toBeNull();
  });

  it('removes the operation’s own config after a confirmation', async () => {
    const onClose = renderModal({
      ...operation,
      pagination_source: 'OPERATION',
      pagination: { strategy: 'LINK_HEADER' },
    });
    fireEvent.click(screen.getByText('Remove'));
    const popup = (await screen.findByText('Remove this setting?')).closest('.ant-popover') as HTMLElement;
    fireEvent.click(within(popup).getByText('Remove'));
    await waitFor(() =>
      expect(mocks.deleteOperationPagination).toHaveBeenCalledWith('c-1', 'GET /users'),
    );
    await waitFor(() => expect(onClose).toHaveBeenCalled());
  });

  it('warns that paging a write operation repeats the write', () => {
    renderModal({ ...operation, write: true });
    expect(screen.getByText(/one approved request repeats the write/)).toBeInTheDocument();
  });

  it('shows the server’s own reason, such as its page limit', async () => {
    const response = {
      data: { error: 'API_PAGINATION_INVALID', detail: 'max_pages must be between 1 and 50' },
      status: 422, statusText: '', headers: {}, config: {} as never,
    } as AxiosResponse;
    mocks.putOperationPagination.mockRejectedValue(
      new AxiosError('x', undefined, undefined, undefined, response),
    );
    const onClose = renderModal();
    await chooseStrategy('Link header');
    await screen.findByLabelText('Page limit');
    type('Page limit', '999');
    fireEvent.click(screen.getByText('Save'));
    expect(await screen.findByText('max_pages must be between 1 and 50')).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });
});
