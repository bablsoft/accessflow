import { describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, renderHook, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { ShortcutCheatSheet } from '@/shortcuts/ShortcutCheatSheet';
import { ShortcutProvider } from '@/shortcuts/ShortcutProvider';
import '@/i18n';
import type { PendingReviewItem } from '@/types/api';
import {
  QueryReviewPreview,
  ReviewPreview,
  TriageShortcuts,
  nextActiveId,
  useOptimisticRemoval,
  useTriageKeys,
} from '..';

const ids = ['a', 'b', 'c'];

function setup(activeId: string | null, extra: Partial<Parameters<typeof useTriageKeys>[0]> = {}) {
  const handlers = {
    onActiveChange: vi.fn(),
    onOpen: vi.fn(),
    onApprove: vi.fn(),
    onReject: vi.fn(),
  };
  const view = renderHook(() => useTriageKeys({ ids, activeId, ...handlers, ...extra }), {
    wrapper: ShortcutProvider,
  });
  return { ...handlers, ...view };
}

const press = (key: string, init: KeyboardEventInit = {}, target: Window | Element = window) =>
  fireEvent.keyDown(target, { key, ...init });

describe('useTriageKeys', () => {
  it('moves within bounds with J/K and the arrow keys', () => {
    const h = setup('a');
    press('j');
    expect(h.onActiveChange).toHaveBeenLastCalledWith('b');
    press('ArrowDown');
    expect(h.onActiveChange).toHaveBeenLastCalledWith('b');
    press('k');
    expect(h.onActiveChange).toHaveBeenLastCalledWith('a');
    press('ArrowUp');
    expect(h.onActiveChange).toHaveBeenLastCalledWith('a');
    h.unmount();
    const last = setup('c');
    press('J');
    expect(last.onActiveChange).toHaveBeenLastCalledWith('c');
  });

  it('leaves Enter to a sortable header and every key to the column chooser and the views picker (#1506, #1507)', () => {
    const h = setup('a');
    const { container } = render(
      <>
        <div className="ant-table-column-has-sorters" />
        <div className="af-column-chooser"><button type="button">Columns</button></div>
        <div className="af-saved-views"><button type="button">View actions</button></div>
      </>,
    );
    press('Enter', {}, container.querySelector('.ant-table-column-has-sorters')!);
    ['Enter', 'a', 'r', 'j', 'ArrowDown'].forEach((key) => {
      press(key, {}, screen.getByText('Columns'));
      press(key, {}, screen.getByText('View actions'));
    });
    for (const handler of [h.onOpen, h.onApprove, h.onReject, h.onActiveChange]) {
      expect(handler).not.toHaveBeenCalled();
    }
    press('Enter', {}, container);
    expect(h.onOpen).toHaveBeenCalledWith('a');
  });

  it('leaves Enter to a focused button or link, but not the other keys (#1514)', () => {
    const h = setup('a');
    render(
      <>
        <button type="button">Reject</button>
        <a href="/queries/a">Query</a>
        <div role="button" tabIndex={0}>Tile</div>
      </>,
    );
    for (const name of ['Reject', 'Query', 'Tile']) press('Enter', {}, screen.getByText(name));
    expect(h.onOpen).not.toHaveBeenCalled();
    press('a', {}, screen.getByText('Reject'));
    expect(h.onApprove).toHaveBeenCalledWith('a');
  });

  it('selects the first row when nothing is selected, and nothing in an empty list', () => {
    const h = setup(null);
    press('K');
    expect(h.onActiveChange).toHaveBeenCalledWith('a');
    press('Enter');
    press('a');
    press('r');
    expect(h.onOpen).not.toHaveBeenCalled();
    expect(h.onApprove).not.toHaveBeenCalled();
    expect(h.onReject).not.toHaveBeenCalled();
    h.unmount();
    const empty = setup(null, { ids: [] });
    press('j');
    expect(empty.onActiveChange).not.toHaveBeenCalled();
  });

  it('runs the action keys on the selected row', () => {
    const h = setup('b');
    press('Enter');
    press('A');
    press('R');
    press('x');
    expect(h.onOpen).toHaveBeenCalledWith('b');
    expect(h.onApprove).toHaveBeenCalledWith('b');
    expect(h.onReject).toHaveBeenCalledWith('b');
  });

  it('ignores chords, typing, open dialogs and a disabled hook', () => {
    const h = setup('a');
    press('a', { ctrlKey: true });
    press('a', { metaKey: true });
    const input = document.createElement('input');
    document.body.appendChild(input);
    press('a', {}, input);
    const modal = document.createElement('div');
    modal.className = 'ant-modal-wrap';
    document.body.appendChild(modal);
    press('a');
    expect(h.onApprove).not.toHaveBeenCalled();
    modal.remove();
    input.remove();
    press('a');
    expect(h.onApprove).toHaveBeenCalledTimes(1);
    h.unmount();
    const off = setup('a', { enabled: false });
    press('a');
    expect(off.onApprove).not.toHaveBeenCalled();
  });

  it('skips keys whose handler is not provided', () => {
    const h = setup('a', { onOpen: undefined, onApprove: undefined, onReject: undefined });
    press('Enter');
    press('a');
    press('r');
    expect(h.onActiveChange).not.toHaveBeenCalled();
  });
});

describe('nextActiveId', () => {
  it('prefers the following row, then the preceding one', () => {
    expect(nextActiveId(ids, 'a')).toBe('b');
    expect(nextActiveId(ids, 'c')).toBe('b');
    expect(nextActiveId(['a'], 'a')).toBeNull();
    expect(nextActiveId(ids, 'zzz')).toBeNull();
  });
});

describe('TriageShortcuts', () => {
  it('opens the cheat sheet, which has no decision keys on a queue without decisions', async () => {
    function Queue({ decisions }: { decisions: boolean }) {
      const decide = decisions ? vi.fn() : undefined;
      useTriageKeys({ ids, activeId: 'a', onActiveChange: vi.fn(), onApprove: decide, onReject: decide });
      return <TriageShortcuts />;
    }
    const tree = (decisions: boolean) => (
      <ShortcutProvider>
        <Queue decisions={decisions} />
        <ShortcutCheatSheet />
      </ShortcutProvider>
    );
    const { rerender } = render(tree(true));
    expect(screen.queryByText('Next request')).toBeNull();
    fireEvent.click(screen.getByLabelText('Keyboard shortcuts'));
    expect(await screen.findByText('Next request')).toBeInTheDocument();
    expect(screen.getByText('Approve')).toBeInTheDocument();
    rerender(tree(false));
    expect(screen.queryByText('Approve')).toBeNull();
    expect(screen.getByText('Next request')).toBeInTheDocument();
  });
});

describe('QueryReviewPreview', () => {
  const item: PendingReviewItem = {
    id: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee',
    datasource: { id: 'ds', name: 'orders-db' },
    submitted_by: { id: 'u', email: 'sub@example.com' },
    sql_text: 'SELECT 1',
    query_type: 'SELECT',
    justification: 'monthly report',
    ai_analysis: { id: 'ai', risk_level: 'HIGH', risk_score: 80, summary: 'Reads a large table' },
    approval_probability: 0.9,
    sql_review_blocking_count: 2,
    current_stage: 1,
    created_at: '2026-05-01T10:00:00Z',
  };

  const show = (value: PendingReviewItem | null, onApprove = vi.fn(), onReject = vi.fn()) =>
    render(
      <MemoryRouter>
        <QueryReviewPreview item={value} onApprove={onApprove} onReject={onReject} />
      </MemoryRouter>,
    );

  it('prompts for a selection when there is none', () => {
    show(null);
    expect(screen.getByText('Nothing selected')).toBeInTheDocument();
  });

  it('shows the request and decides from the panel', () => {
    const onApprove = vi.fn();
    const onReject = vi.fn();
    show(item, onApprove, onReject);
    expect(screen.getByText('aaaaaaaa')).toBeInTheDocument();
    expect(screen.getByText('monthly report')).toBeInTheDocument();
    expect(screen.getByText('Reads a large table')).toBeInTheDocument();
    expect(screen.getByText('SQL review')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Approve/ }));
    fireEvent.click(screen.getByRole('button', { name: /Reject/ }));
    expect(onApprove).toHaveBeenCalledWith(item.id);
    expect(onReject).toHaveBeenCalledWith(item.id);
  });

  it('shows the approval progress of the selected request (#1363)', () => {
    show({
      ...item,
      review_progress: {
        current_stage: 1,
        stage_position: 1,
        total_stages: 1,
        required_approvals: 2,
        approvals_granted: 1,
        approvers: [{ id: 'u-ann', email: 'ann@example.com', display_name: 'Ann' }],
      },
    });
    expect(screen.getByText('Approvals')).toBeInTheDocument();
    expect(screen.getByText('1 of 2 approvals')).toBeInTheDocument();
    expect(screen.getByText('Approved by Ann')).toBeInTheDocument();
  });

  it('leaves the progress row out when the request carries none (#1363)', () => {
    show(item);
    expect(screen.queryByText('Approvals')).toBeNull();
  });

  it('omits the optional sections when the request has none', () => {
    show({ ...item, justification: '', ai_analysis: null, approval_probability: null, sql_review_blocking_count: 0 });
    expect(screen.queryByText('Justification')).toBeNull();
    expect(screen.queryByText('AI summary')).toBeNull();
    expect(screen.queryByText('SQL review')).toBeNull();
  });
});

describe('ReviewPreview', () => {
  const content = {
    id: 'r1',
    heading: 'v1.2.3',
    meta: [{ label: 'Pipeline', value: 'checkout' }],
    sections: [
      { label: 'Justification', content: 'hotfix' },
      { label: 'AI summary', content: '' },
      { label: 'Diff', content: <code>+1</code> },
    ],
    detailsHref: '/deployments/r1',
  };

  it('renders meta, non-empty sections and the details link', () => {
    render(
      <MemoryRouter>
        <ReviewPreview content={content} onApprove={vi.fn()} onReject={vi.fn()} />
      </MemoryRouter>,
    );
    expect(screen.getByText('v1.2.3')).toBeInTheDocument();
    expect(screen.getByText('checkout')).toBeInTheDocument();
    expect(screen.getByText('hotfix')).toBeInTheDocument();
    expect(screen.getByText('+1')).toBeInTheDocument();
    expect(screen.queryByText('AI summary')).toBeNull();
    expect(screen.getByText(/Open full details/).closest('a')).toHaveAttribute('href', '/deployments/r1');
  });

  it('hides the decision buttons when the request is not decidable', () => {
    render(
      <MemoryRouter>
        <ReviewPreview content={{ ...content, decidable: false }} onApprove={vi.fn()} onReject={vi.fn()} />
      </MemoryRouter>,
    );
    expect(screen.queryByRole('button', { name: /Approve/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Reject/ })).toBeNull();
  });
});

describe('useOptimisticRemoval', () => {
  interface Row { id: string }
  interface RowPage { content: Row[]; total: number }
  const KEY = ['queue', { page: 0 }];

  function setup(seed?: RowPage) {
    const client = new QueryClient();
    if (seed) client.setQueryData(KEY, seed);
    const wrapper = ({ children }: { children: ReactNode }) => (
      <QueryClientProvider client={client}>{children}</QueryClientProvider>
    );
    const view = renderHook(() => useOptimisticRemoval<Row, RowPage>(KEY, (r) => r.id), { wrapper });
    return { client, ...view };
  }

  it('removes the row from the cached page and restores the snapshot', async () => {
    const seed = { content: [{ id: 'a' }, { id: 'b' }], total: 2 };
    const { client, result } = setup(seed);
    let snapshot: Awaited<ReturnType<typeof result.current.remove>> | undefined;
    await act(async () => {
      snapshot = await result.current.remove('a');
    });
    expect(client.getQueryData<RowPage>(KEY)?.content).toEqual([{ id: 'b' }]);
    expect(client.getQueryData<RowPage>(KEY)?.total).toBe(2);
    act(() => result.current.restore(snapshot));
    expect(client.getQueryData<RowPage>(KEY)).toEqual(seed);
  });

  it('is a no-op when nothing is cached yet', async () => {
    const { client, result } = setup();
    let snapshot: Awaited<ReturnType<typeof result.current.remove>> | undefined;
    await act(async () => {
      snapshot = await result.current.remove('a');
    });
    expect(snapshot?.previous).toBeUndefined();
    act(() => result.current.restore(snapshot));
    act(() => result.current.restore(undefined));
    expect(client.getQueryData(KEY)).toBeUndefined();
  });
});

