import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { AxiosError, type AxiosResponse } from 'axios';
import '@/i18n';
import { ListEmpty, ListState } from '../ListState';

const refused = new AxiosError('failed', 'ERR_BAD_RESPONSE', undefined, undefined, {
  status: 500,
  data: { detail: 'database is on fire' },
} as AxiosResponse);
const failure = (loaded = false) => ({ error: refused, retrying: false, retry: vi.fn(), loaded });
const cards = <div>cards</div>;
const isBusy = (container: HTMLElement) => container.querySelector('[aria-busy="true"]') !== null;

describe('ListState', () => {
  it('shows its children when there is something to show', () => {
    render(
      <ListState empty={false} emptyTitle="Nothing yet">
        {cards}
      </ListState>,
    );
    expect(screen.getByText('cards')).toBeInTheDocument();
    expect(screen.queryByText('Nothing yet')).toBeNull();
  });

  it('shows a skeleton while loading, the default one or its own', () => {
    const { container, rerender } = render(
      <ListState loading empty emptyTitle="Nothing yet">
        {cards}
      </ListState>,
    );
    expect(isBusy(container)).toBe(true);
    expect(container.querySelector('.ant-skeleton')).not.toBeNull();
    expect(screen.queryByText('Nothing yet')).toBeNull();

    rerender(
      <ListState loading skeleton={<i>own skeleton</i>} empty>
        {cards}
      </ListState>,
    );
    expect(screen.getByText('own skeleton')).toBeInTheDocument();
    expect(container.querySelector('.ant-skeleton')).toBeNull();
  });

  it('shows the failure alone, with the server message, while it reads again', () => {
    const failed = failure();
    const { container } = render(
      <ListState loading empty failure={failed} emptyTitle="Nothing yet">
        {cards}
      </ListState>,
    );
    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('Could not load the list');
    expect(alert).toHaveTextContent('database is on fire');
    expect(isBusy(container)).toBe(false);
    expect(screen.queryByText('Nothing yet')).toBeNull();
    expect(screen.queryByText('cards')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /Retry/ }));
    expect(failed.retry).toHaveBeenCalledTimes(1);
  });

  it('keeps what was loaded below the failure, under the title of the page', () => {
    render(
      <ListState empty={false} failure={failure(true)} errorTitle="Could not load the cards">
        {cards}
      </ListState>,
    );
    expect(screen.getByRole('alert')).toHaveTextContent('Could not load the cards');
    expect(screen.getByText('cards')).toBeInTheDocument();
  });

  it('says below the failure that a filter hides what was loaded', () => {
    const { rerender } = render(
      <ListState empty filtered failure={failure(true)} onClearFilters={vi.fn()}>
        {cards}
      </ListState>,
    );
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Clear filters' })).toBeInTheDocument();

    // Nothing was loaded: whether the filter matches is not known.
    rerender(
      <ListState empty filtered failure={failure(false)} onClearFilters={vi.fn()}>
        {cards}
      </ListState>,
    );
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(screen.queryByText('No matches')).toBeNull();
  });

  it('does not show rows of another page below the failure', () => {
    render(
      <ListState empty={false} failure={failure(false)}>
        {cards}
      </ListState>,
    );
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(screen.queryByText('cards')).toBeNull();
  });

  it('shows the empty state with its next step', () => {
    render(
      <ListState
        empty
        emptyTitle="Nothing yet"
        emptyDescription="Add one"
        emptyIcon={<i>icon</i>}
        emptyAction={<button type="button">Add</button>}
      >
        {cards}
      </ListState>,
    );
    expect(screen.getByText('Nothing yet')).toBeInTheDocument();
    expect(screen.getByText('Add one')).toBeInTheDocument();
    expect(screen.getByText('icon')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Add' })).toBeInTheDocument();
    expect(screen.queryByText('cards')).toBeNull();
  });
});

describe('ListEmpty', () => {
  it('says that nothing matches, and offers to clear the filters if it can', () => {
    const onClearFilters = vi.fn();
    const { rerender } = render(
      <ListEmpty filtered onClearFilters={onClearFilters} emptyTitle="Nothing yet" />,
    );
    expect(screen.getByText('No matches')).toBeInTheDocument();
    expect(screen.queryByText('Nothing yet')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(onClearFilters).toHaveBeenCalledTimes(1);

    rerender(<ListEmpty filtered />);
    expect(screen.getByText('No matches')).toBeInTheDocument();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('renders nothing without a title', () => {
    const { container } = render(<ListEmpty />);
    expect(container).toBeEmptyDOMElement();
  });
});
