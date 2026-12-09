import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import { bklitChartMocks } from './chartsTestMocks';

vi.mock('@/components/charts', () => bklitChartMocks());

const { StatTile } = await import('./StatTile');

describe('StatTile', () => {
  it('renders label, value and children, and opens on click', () => {
    const onOpen = vi.fn();
    render(
      <StatTile label="Open queries" value={7} testId="dashboard-stat-open" onOpen={onOpen}>
        <span data-testid="breakdown" />
      </StatTile>,
    );
    expect(screen.getByText('Open queries')).toBeInTheDocument();
    expect(screen.getByText('7')).toBeInTheDocument();
    expect(screen.getByTestId('breakdown')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('dashboard-stat-open'));
    expect(onOpen).toHaveBeenCalledTimes(1);
  });

  it('opens via Enter and Space keys', () => {
    const onOpen = vi.fn();
    render(<StatTile label="Pending" value={1} testId="t" onOpen={onOpen} />);
    const tile = screen.getByTestId('t');
    fireEvent.keyDown(tile, { key: 'Enter' });
    fireEvent.keyDown(tile, { key: ' ' });
    fireEvent.keyDown(tile, { key: 'Escape' });
    expect(onOpen).toHaveBeenCalledTimes(2);
  });

  it('is keyboard-focusable with a localized aria-label', () => {
    render(<StatTile label="Pending" value={1} testId="t" onOpen={() => {}} />);
    const tile = screen.getByTestId('t');
    expect(tile).toHaveAttribute('tabindex', '0');
    expect(tile).toHaveAttribute('aria-label', 'Open Pending');
    // The count and footer are the button's description, so they are still announced.
    expect(tile).toHaveAccessibleDescription(expect.stringContaining('1'));
  });

  it('renders the sparkline and delta chip when a trend is provided', () => {
    render(
      <StatTile
        label="Open queries"
        value={7}
        testId="t"
        onOpen={() => {}}
        trend={{
          spark: [
            { date: new Date('2026-08-01'), value: 1 },
            { date: new Date('2026-08-02'), value: 4 },
          ],
          delta: 3,
          previous: 1,
        }}
      />,
    );
    expect(screen.getByTestId('bklit-line-chart')).toHaveAttribute('data-rows', '2');
    expect(screen.getByTestId('bklit-line')).toHaveAttribute('data-key', 'value');
  });

  it('omits the sparkline for a single-point trend', () => {
    render(
      <StatTile
        label="Open queries"
        value={7}
        testId="t"
        onOpen={() => {}}
        trend={{ spark: [{ date: new Date('2026-08-01'), value: 1 }], delta: 1, previous: 0 }}
      />,
    );
    expect(screen.queryByTestId('bklit-line-chart')).not.toBeInTheDocument();
  });

  it('shows the hint line, and a footer child replaces it', () => {
    const { rerender } = render(
      <StatTile label="Open" value={0} testId="t" onOpen={() => {}} hint="Nothing open" />,
    );
    expect(screen.getByText('Nothing open')).toBeInTheDocument();
    rerender(
      <StatTile label="Open" value={0} testId="t" onOpen={() => {}} hint="Nothing open">
        <span data-testid="footer" />
      </StatTile>,
    );
    expect(screen.queryByText('Nothing open')).not.toBeInTheDocument();
    expect(screen.getByTestId('footer')).toBeInTheDocument();
  });

  it('flags an attention tile only while its count is above zero', () => {
    const { rerender } = render(
      <StatTile label="Pending" value={3} testId="t" onOpen={() => {}} tone="attention" />,
    );
    expect(screen.getByTestId('t')).toHaveClass('af-stat-tile--attention');
    rerender(<StatTile label="Pending" value={0} testId="t" onOpen={() => {}} tone="attention" />);
    expect(screen.getByTestId('t')).not.toHaveClass('af-stat-tile--attention');
    rerender(<StatTile label="Pending" value={3} testId="t" onOpen={() => {}} />);
    expect(screen.getByTestId('t')).not.toHaveClass('af-stat-tile--attention');
  });

  it('renders the icon chip and groups large values', () => {
    render(
      <StatTile
        label="Open"
        value={12345}
        testId="t"
        onOpen={() => {}}
        icon={<span data-testid="icon" />}
      />,
    );
    expect(screen.getByTestId('icon').parentElement).toHaveClass('af-stat-icon');
    expect(screen.getByText('12,345')).toBeInTheDocument();
  });
});
