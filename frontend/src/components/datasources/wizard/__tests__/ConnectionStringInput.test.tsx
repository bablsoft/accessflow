import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import '@/i18n';
import type { DatasourceTypeOption } from '@/types/api';
import { ConnectionStringInput } from '../ConnectionStringInput';
import type { ConnectionStringOutcome } from '../connectionStringFill';

const PG = { code: 'POSTGRESQL', display_name: 'PostgreSQL' } as DatasourceTypeOption;
const MYSQL = { code: 'MYSQL', display_name: 'MySQL' } as DatasourceTypeOption;
const RAW = 'postgres://svc:s3cret@db.internal/app';

function setup(outcome: ConnectionStringOutcome | null = null) {
  const onApply = vi.fn();
  const onDismiss = vi.fn();
  const onSubmit = vi.fn((event: React.SyntheticEvent) => event.preventDefault());
  render(
    <form onSubmit={onSubmit}>
      <ConnectionStringInput outcome={outcome} onApply={onApply} onDismiss={onDismiss} />
    </form>,
  );
  const input = screen.getByLabelText<HTMLInputElement>('Connection string');
  return { input, onApply, onDismiss, onSubmit };
}

describe('ConnectionStringInput', () => {
  it('is masked, labelled and out of reach of autofill', () => {
    const { input } = setup();
    expect(input).toHaveAttribute('type', 'password');
    expect(input).toHaveAttribute('autocomplete', 'off');
    expect(input).not.toHaveAttribute('name');
    expect(input).toHaveAccessibleDescription(/password goes only into the password field/);
  });

  it('applies a paste without letting it become the value', () => {
    const { input, onApply } = setup();
    const notPrevented = fireEvent.paste(input, { clipboardData: { getData: () => RAW } });
    expect(notPrevented).toBe(false);
    expect(onApply).toHaveBeenCalledExactlyOnceWith(RAW);
    expect(input).toHaveValue('');
  });

  it('applies typed text with the button and empties the input', () => {
    const { input, onApply } = setup();
    const button = screen.getByRole('button', { name: 'Apply' });
    expect(button).toBeDisabled();
    fireEvent.change(input, { target: { value: RAW } });
    fireEvent.click(button);
    expect(onApply).toHaveBeenCalledExactlyOnceWith(RAW);
    expect(input).toHaveValue('');
    expect(input).toHaveFocus();
  });

  it('applies on Enter without submitting the form around it', () => {
    const { input, onApply, onSubmit } = setup();
    fireEvent.change(input, { target: { value: RAW } });
    const notPrevented = fireEvent.keyDown(input, { key: 'Enter', keyCode: 13 });
    expect(notPrevented).toBe(false);
    expect(onApply).toHaveBeenCalledExactlyOnceWith(RAW);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('scrolls the result into view', async () => {
    const scrollIntoView = vi.fn();
    Element.prototype.scrollIntoView = scrollIntoView;
    try {
      setup({ kind: 'unrecognised' });
      expect(scrollIntoView).not.toHaveBeenCalled();
      await waitFor(() => expect(scrollIntoView).toHaveBeenCalledOnce());
    } finally {
      Reflect.deleteProperty(Element.prototype, 'scrollIntoView');
    }
  });

  it('ignores an empty paste', () => {
    const { input, onApply } = setup();
    fireEvent.paste(input, { clipboardData: { getData: () => '  ' } });
    expect(onApply).not.toHaveBeenCalled();
  });

  it('puts the outcome into a live region that was there before it', async () => {
    setup({ kind: 'unrecognised' });
    expect(screen.getByRole('status')).toBeEmptyDOMElement();
    await waitFor(() => expect(screen.getByRole('status')).not.toBeEmptyDOMElement());
  });

  it('lists what was filled and ignored by name', async () => {
    const { onDismiss } = setup({
      kind: 'applied',
      type: PG,
      fields: ['host', 'port', 'password'],
      ignored: ['application_name'],
      issues: ['ORACLE_SID'],
    });
    const status = screen.getByRole('status');
    await waitFor(() =>
      expect(status).toHaveTextContent('PostgreSQL connection string applied'),
    );
    expect(status).toHaveTextContent('Filled in: Host, Port, Password.');
    expect(status).toHaveTextContent('The password was moved to the password field.');
    expect(status).toHaveTextContent('Not used: application_name.');
    expect(status).toHaveTextContent(/names an Oracle SID/);
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(onDismiss).toHaveBeenCalledOnce();
  });

  it('says nothing about a password or ignored parameters when there were none', async () => {
    setup({ kind: 'applied', type: PG, fields: ['host'], ignored: [], issues: [] });
    await screen.findByText('Filled in: Host.');
    expect(screen.queryByText(/password was moved/)).toBeNull();
    expect(screen.queryByText(/Not used/)).toBeNull();
  });

  it.each<[ConnectionStringOutcome, RegExp]>([
    [{ kind: 'unrecognised' }, /not a connection string AccessFlow recognises.*%40 for @/],
    [
      { kind: 'unsupported', type: PG, issues: ['MULTIPLE_HOSTS'] },
      /PostgreSQL connection string cannot be used.*several servers/,
    ],
    [
      { kind: 'mismatch', detected: MYSQL, selected: PG },
      /This is a MySQL connection string, but you chose PostgreSQL/,
    ],
    [{ kind: 'unavailable', type: MYSQL }, /MySQL connection string, but its driver is not/],
  ])('explains why nothing changed (%#)', async (outcome, text) => {
    setup(outcome);
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent(text));
  });
});
