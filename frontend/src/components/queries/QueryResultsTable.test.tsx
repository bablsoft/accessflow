import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { I18nextProvider } from 'react-i18next';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntApp } from 'antd';
import i18n from '@/i18n';
import { QueryResultsTable } from './QueryResultsTable';
import { resultExportKeys } from '@/api/resultExport';
import type { ExportDecision, QueryResultsPage } from '@/types/api';
import { problemError } from '@/mocks/problemError';

const { getQueryResultsMock, fetchExportDecisionMock, downloadResultExportMock, downloadBlobMock } =
  vi.hoisted(() => ({
    getQueryResultsMock: vi.fn(),
    fetchExportDecisionMock: vi.fn(),
    downloadResultExportMock: vi.fn(),
    downloadBlobMock: vi.fn(),
  }));

vi.mock('@/api/queries', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/queries')>();
  return { ...actual, getQueryResults: getQueryResultsMock };
});

vi.mock('@/api/resultExport', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/resultExport')>();
  return {
    ...actual,
    fetchExportDecision: fetchExportDecisionMock,
    downloadResultExport: downloadResultExportMock,
  };
});

vi.mock('@/utils/downloadBlob', () => ({ downloadBlob: downloadBlobMock }));

function renderTable() {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false, staleTime: Infinity } },
  });
  const ui = (queryId: string) => (
    <QueryClientProvider client={client}>
      <I18nextProvider i18n={i18n}>
        <AntApp>
          <QueryResultsTable queryId={queryId} />
        </AntApp>
      </I18nextProvider>
    </QueryClientProvider>
  );
  const view = render(ui('q-1'));
  return { ...view, client, showQuery: (queryId: string) => view.rerender(ui(queryId)) };
}

function page(overrides: Partial<QueryResultsPage>): QueryResultsPage {
  return {
    columns: [{ name: 'id', type: 'uuid' }],
    rows: [['1']],
    row_count: 1,
    truncated: false,
    page: 0,
    size: 50,
    ...overrides,
  };
}

function decision(overrides: Partial<ExportDecision>): ExportDecision {
  return {
    allowed: true,
    effective_mode: 'ALLOW',
    row_cap: null,
    watermark: false,
    policy_ids: [],
    classifications_present: [],
    ...overrides,
  };
}

describe('QueryResultsTable', () => {
  beforeEach(() => {
    getQueryResultsMock.mockReset();
    fetchExportDecisionMock.mockReset();
    downloadResultExportMock.mockReset();
    downloadBlobMock.mockReset();
    // Default: decision endpoint unavailable — the export button simply hides.
    fetchExportDecisionMock.mockRejectedValue(new Error('nope'));
  });

  it('renders rows without a truncation footer when not truncated', async () => {
    getQueryResultsMock.mockResolvedValue(page({}));
    renderTable();
    expect((await screen.findAllByText('id')).length).toBeGreaterThan(0);
    expect(screen.queryByText(/truncated/i)).not.toBeInTheDocument();
  });

  it('renders the row-limit footer when truncated without a reason', async () => {
    getQueryResultsMock.mockResolvedValue(page({ truncated: true }));
    renderTable();
    expect(
      await screen.findByText(/truncated at the submitter's effective row limit/i),
    ).toBeInTheDocument();
  });

  it('renders the byte-limit footer when truncated_reason is BYTE_LIMIT', async () => {
    getQueryResultsMock.mockResolvedValue(
      page({ truncated: true, truncated_reason: 'BYTE_LIMIT' }),
    );
    renderTable();
    expect(
      await screen.findByText(/truncated by the result size limit/i),
    ).toBeInTheDocument();
  });

  it('renders the data-budget footer when truncated_reason is DATA_BUDGET', async () => {
    getQueryResultsMock.mockResolvedValue(
      page({ truncated: true, truncated_reason: 'DATA_BUDGET' }),
    );
    renderTable();
    expect(
      await screen.findByText(/capped at your remaining data budget/i),
    ).toBeInTheDocument();
  });

  it('hides the export button while the decision is unavailable', async () => {
    getQueryResultsMock.mockResolvedValue(page({}));
    renderTable();
    await screen.findAllByText('id');
    expect(screen.queryByRole('button', { name: /export/i })).not.toBeInTheDocument();
  });

  it('shows an enabled export button when the decision allows', async () => {
    getQueryResultsMock.mockResolvedValue(page({}));
    fetchExportDecisionMock.mockResolvedValue(decision({}));
    renderTable();
    const button = await screen.findByRole('button', { name: /export/i });
    expect(button).toBeEnabled();
  });

  it('disables the export button when denied and names the classifications', async () => {
    getQueryResultsMock.mockResolvedValue(page({}));
    fetchExportDecisionMock.mockResolvedValue(
      decision({
        allowed: false,
        effective_mode: 'DENY_CLASSIFIED',
        classifications_present: ['PCI', 'PHI'],
      }),
    );
    renderTable();
    // The denied reason rides on the button's accessible name (aria-label + tooltip pair),
    // per the repo convention of asserting labels rather than AntD tooltip popups.
    const button = await screen.findByRole('button', { name: /PCI, PHI/ });
    expect(button).toBeDisabled();
  });

  it('downloads the CSV export through downloadBlob on menu click', async () => {
    getQueryResultsMock.mockResolvedValue(page({}));
    fetchExportDecisionMock.mockResolvedValue(decision({}));
    downloadResultExportMock.mockResolvedValue({
      blob: new Blob(['id\r\n1\r\n']),
      filename: 'query-results-abc-20260818T093000Z.csv',
      signature: 'sig',
      signatureAlgorithm: 'SHA256withRSA',
      contentSha256: 'sha',
      truncated: false,
    });
    renderTable();
    fireEvent.click(await screen.findByRole('button', { name: /export/i }));
    fireEvent.click(await screen.findByText(/export csv/i));
    await waitFor(() => expect(downloadResultExportMock).toHaveBeenCalled());
    expect(downloadResultExportMock.mock.calls[0]?.[0]).toBe('q-1');
    expect(downloadResultExportMock.mock.calls[0]?.[1]).toBe('CSV');
    await waitFor(() =>
      expect(downloadBlobMock.mock.calls[0]?.[0]).toMatchObject({
        filename: 'query-results-abc-20260818T093000Z.csv',
      }),
    );
  });

  it('downloads PDF via the menu and warns when the export was truncated', async () => {
    getQueryResultsMock.mockResolvedValue(page({}));
    fetchExportDecisionMock.mockResolvedValue(decision({ effective_mode: 'ROW_CAP', row_cap: 1 }));
    downloadResultExportMock.mockResolvedValue({
      blob: new Blob(['id\r\n1\r\n']),
      filename: 'query-results-abc-20260818T093000Z.pdf',
      signature: 'sig',
      signatureAlgorithm: 'SHA256withRSA',
      contentSha256: 'sha',
      truncated: true,
    });
    renderTable();
    fireEvent.click(await screen.findByRole('button', { name: /export/i }));
    fireEvent.click(await screen.findByText(/export pdf/i));
    await waitFor(() =>
      expect(downloadResultExportMock.mock.calls[0]?.[1]).toBe('PDF'),
    );
    expect(
      await screen.findByText(/truncated at the configured row cap/i),
    ).toBeInTheDocument();
  });

  it('surfaces an error toast when the export fails', async () => {
    getQueryResultsMock.mockResolvedValue(page({}));
    fetchExportDecisionMock.mockResolvedValue(decision({}));
    downloadResultExportMock.mockRejectedValue(problemError('boom'));
    renderTable();
    fireEvent.click(await screen.findByRole('button', { name: /export/i }));
    fireEvent.click(await screen.findByText(/export csv/i));
    // apiErrorMessage surfaces the error's own message for non-axios errors.
    expect(await screen.findByText(/boom/)).toBeInTheDocument();
    expect(downloadBlobMock).not.toHaveBeenCalled();
  });

  describe('bulk copy', () => {
    const copyRow = () => screen.queryAllByRole('button', { name: 'Copy row' });

    it('is offered when the policy allows an unstamped export', async () => {
      getQueryResultsMock.mockResolvedValue(page({}));
      fetchExportDecisionMock.mockResolvedValue(decision({}));
      renderTable();
      await waitFor(() => expect(copyRow()).toHaveLength(1));
    });

    it.each([
      ['denied', decision({ allowed: false, effective_mode: 'DENY_CLASSIFIED' })],
      ['watermarked', decision({ effective_mode: 'WATERMARK', watermark: true })],
      ['row-capped', decision({ effective_mode: 'ROW_CAP', row_cap: 10, watermark: true })],
      ['row-capped without a stamp', decision({ effective_mode: 'ROW_CAP', row_cap: 10 })],
    ])('is not offered when the export is %s', async (_, value) => {
      getQueryResultsMock.mockResolvedValue(page({}));
      fetchExportDecisionMock.mockResolvedValue(value);
      renderTable();
      await screen.findByText('Export');
      await screen.findByRole('cell', { name: '1' });
      expect(copyRow()).toHaveLength(0);
    });

    it('is not offered while the decision loads or after it failed', async () => {
      getQueryResultsMock.mockResolvedValue(page({}));
      let fail = (_: Error) => {};
      fetchExportDecisionMock.mockReturnValue(
        new Promise((_, reject) => {
          fail = reject;
        }),
      );
      renderTable();
      await screen.findByRole('cell', { name: '1' });
      expect(copyRow()).toHaveLength(0);
      await act(async () => fail(problemError('nope')));
      expect(copyRow()).toHaveLength(0);
    });

    it('is withdrawn while an earlier decision is fetched again', async () => {
      getQueryResultsMock.mockResolvedValue(page({}));
      fetchExportDecisionMock.mockResolvedValue(decision({}));
      const { client } = renderTable();
      await waitFor(() => expect(copyRow()).toHaveLength(1));
      fetchExportDecisionMock.mockReturnValue(new Promise(() => {}));
      act(() => void client.invalidateQueries({ queryKey: resultExportKeys.all }));
      await waitFor(() => expect(copyRow()).toHaveLength(0));
    });
  });

  describe('grid state', () => {
    const rows = () => document.querySelectorAll('tr.ant-table-row');

    beforeEach(() => {
      getQueryResultsMock.mockImplementation((_id: string, index: number, size: number) =>
        Promise.resolve(
          page({
            rows: index === 0 ? [['a1'], ['b1']] : [['a2'], ['a3'], ['b2']],
            row_count: 53,
            page: index,
            size,
          }),
        ),
      );
    });

    async function filterById(value: string) {
      fireEvent.click(await screen.findByRole('button', { name: 'Filter id' }));
      fireEvent.change(await screen.findByRole('textbox', { name: 'Filter id' }), {
        target: { value },
      });
      fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
    }

    it('survives paging and the JSON view, and asks for each page once', async () => {
      renderTable();
      await filterById('a');
      expect(rows()).toHaveLength(1);

      fireEvent.click(screen.getByRole('button', { name: 'Page 2' }));
      expect(await screen.findByRole('cell', { name: 'a2' })).toBeInTheDocument();
      expect(rows()).toHaveLength(2);
      expect(screen.getByRole('status')).toHaveTextContent('2 of 3 rows');

      // A filter applied on a later page stays on it.
      fireEvent.click(screen.getByRole('button', { name: 'Clear' }));
      await filterById('a3');
      expect(rows()).toHaveLength(1);
      fireEvent.click(screen.getByRole('columnheader', { name: 'id' }));

      fireEvent.click(screen.getByText('JSON'));
      expect(document.querySelector('pre')).toHaveTextContent('b2');
      fireEvent.click(screen.getByText('Table'));
      expect(rows()).toHaveLength(1);
      expect(getQueryResultsMock.mock.calls).toEqual([
        ['q-1', 0, 50],
        ['q-1', 1, 50],
      ]);
    });

    it('does not render the cells again while a column is resized', async () => {
      fetchExportDecisionMock.mockResolvedValue(decision({}));
      const rendered = vi.fn(() => 'value');
      getQueryResultsMock.mockResolvedValue(page({ rows: [[{ toJSON: rendered }]] }));
      renderTable();
      const handle = await screen.findByRole('separator', { name: 'Resize column id' });
      await screen.findByText('Export');
      const before = rendered.mock.calls.length;
      fireEvent.keyDown(handle, { key: 'End' });
      expect(handle).toHaveAttribute('aria-valuenow', '800');
      expect(rendered).toHaveBeenCalledTimes(before);
    });

    it('starts again for another query', async () => {
      const { showQuery } = renderTable();
      await filterById('a');
      expect(rows()).toHaveLength(1);
      showQuery('q-2');
      expect(await screen.findByRole('cell', { name: 'b1' })).toBeInTheDocument();
      expect(screen.getByRole('status')).toBeEmptyDOMElement();
      expect(getQueryResultsMock).toHaveBeenLastCalledWith('q-2', 0, 50);
    });
  });
});
