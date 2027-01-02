import { beforeEach, describe, expect, it } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import '@/i18n';
import type { ColumnOption } from '@/hooks/useColumnVisibility';
import { usePreferencesStore } from '@/store/preferencesStore';
import { ColumnChooser } from '../ColumnChooser';

const COLUMNS = [
  { key: 'id', label: 'ID', locked: true },
  { key: 'risk', label: 'Risk' },
  { key: 'created_at', label: 'Created' },
];

const hidden = () => usePreferencesStore.getState().listColumns.queries;

function open(columns: ColumnOption[] = COLUMNS) {
  render(
    <>
      <ColumnChooser listKey="queries" columns={columns} />
      <button type="button">elsewhere</button>
    </>,
  );
  const button = screen.getByRole('button', { name: /Columns/ });
  fireEvent.click(button);
  return button;
}

describe('ColumnChooser', () => {
  beforeEach(() => usePreferencesStore.setState({ listColumns: {} }));

  it('hides and shows a column', () => {
    open();
    const risk = screen.getByLabelText('Risk');
    expect(risk).toBeChecked();
    fireEvent.click(risk);
    expect(hidden()).toEqual(['risk']);
    expect(risk).not.toBeChecked();
    fireEvent.click(risk);
    expect(hidden()).toEqual([]);
  });

  it('keeps a locked column checked and disabled, and says why', () => {
    usePreferencesStore.setState({ listColumns: { queries: ['id'] } });
    open();
    const id = screen.getByLabelText(/^ID/);
    expect(id).toBeChecked();
    expect(id).toBeDisabled();
    expect(screen.getByText('Always shown')).toBeInTheDocument();
  });

  it('keeps a key it does not know when another column changes, and resets all of them', () => {
    usePreferencesStore.setState({ listColumns: { queries: ['fromTheFuture'] } });
    open();
    fireEvent.click(screen.getByLabelText('Risk'));
    expect(hidden()).toEqual(['fromTheFuture', 'risk']);
    const reset = screen.getByRole('button', { name: 'Reset to default' });
    reset.focus();
    fireEvent.click(reset);
    expect(hidden()).toEqual([]);
    // Disabling it here would drop the keyboard focus.
    expect(reset).toHaveFocus();
    expect(reset).toBeEnabled();
  });

  it('does not offer a column the screen has no room for', () => {
    open([...COLUMNS, { key: 'submitter', label: 'Submitter', offScreen: true }]);
    expect(screen.getByLabelText('Risk')).toBeInTheDocument();
    expect(screen.queryByLabelText('Submitter')).toBeNull();
  });

  it('closes on Escape and gives the focus back to the button', async () => {
    const button = open();
    expect(button).toHaveAttribute('aria-expanded', 'true');
    expect(button).not.toHaveAccessibleDescription();
    const risk = screen.getByLabelText('Risk');
    risk.focus();
    fireEvent.keyDown(risk, { key: 'Escape' });
    await waitFor(() => expect(button).toHaveAttribute('aria-expanded', 'false'));
    expect(button).toHaveFocus();
  });

  it('closes when the focus moves on, but not while it stays inside', async () => {
    const button = open();
    const risk = screen.getByLabelText('Risk');
    fireEvent.blur(risk, { relatedTarget: screen.getByLabelText('Created') });
    expect(button).toHaveAttribute('aria-expanded', 'true');
    fireEvent.blur(risk, { relatedTarget: screen.getByText('elsewhere') });
    await waitFor(() => expect(button).toHaveAttribute('aria-expanded', 'false'));
  });
});
