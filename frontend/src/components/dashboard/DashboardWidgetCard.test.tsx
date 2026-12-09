import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { DndContext } from '@dnd-kit/core';
import { SortableContext } from '@dnd-kit/sortable';
import type { ComponentProps } from 'react';
import '@/i18n';
import { DashboardWidgetCard } from './DashboardWidgetCard';

type CardProps = ComponentProps<typeof DashboardWidgetCard>;

function renderCard(overrides: Partial<CardProps> = {}) {
  const props: CardProps = {
    id: 'trends',
    title: 'Query trends',
    collapsed: false,
    span: 8,
    nextSize: 'full',
    onToggleCollapsed: vi.fn(),
    onResize: vi.fn(),
    children: <div data-testid="widget-content" />,
    ...overrides,
  };
  render(
    <DndContext>
      <SortableContext items={[props.id]}>
        <DashboardWidgetCard {...props} />
      </SortableContext>
    </DndContext>,
  );
  return props;
}

describe('DashboardWidgetCard', () => {
  it('renders a labelled region with its title, content and grid span', () => {
    renderCard();
    const card = screen.getByTestId('dashboard-widget-trends');
    expect(card).toHaveAttribute('aria-label', 'Query trends');
    expect(card).toHaveClass('af-widget', 'af-span-8');
    expect(card).not.toHaveClass('is-collapsed');
    expect(screen.getByRole('heading', { name: 'Query trends' })).toBeInTheDocument();
    expect(screen.getByTestId('widget-content')).toBeInTheDocument();
  });

  it('shows the count badge only for a positive number', () => {
    renderCard({ badge: 4 });
    expect(screen.getByText('4')).toHaveClass('af-widget-count');
  });

  it('omits the badge for zero', () => {
    renderCard({ badge: 0 });
    expect(document.querySelector('.af-widget-count')).toBeNull();
  });

  it('names the width the resize button moves to and reports the click', () => {
    const props = renderCard({ nextSize: 'third' });
    fireEvent.click(
      screen.getByLabelText('Resize the Query trends widget to one third width'),
    );
    expect(props.onResize).toHaveBeenCalledTimes(1);
  });

  it('drops the resize button when no next size is offered', () => {
    renderCard({ nextSize: undefined });
    expect(screen.queryByLabelText(/resize/i)).not.toBeInTheDocument();
  });

  it('hides the body when collapsed and offers to expand it', () => {
    const props = renderCard({ collapsed: true });
    expect(screen.getByTestId('dashboard-widget-trends')).toHaveClass('is-collapsed');
    expect(screen.queryByTestId('widget-content')).not.toBeInTheDocument();
    const toggle = screen.getByLabelText('Expand widget');
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(toggle);
    expect(props.onToggleCollapsed).toHaveBeenCalledTimes(1);
  });

  it('offers to collapse an expanded card', () => {
    renderCard();
    expect(screen.getByLabelText('Collapse widget')).toHaveAttribute('aria-expanded', 'true');
  });

  it('exposes a drag handle named after the widget', () => {
    renderCard();
    expect(screen.getByLabelText('Reorder the Query trends widget')).toHaveClass('af-widget-handle');
  });
});
