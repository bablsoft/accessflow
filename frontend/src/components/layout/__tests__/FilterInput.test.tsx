import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { FILTER_COMMIT_DELAY_MS, FilterInput } from '../FilterInput';

const onCommit = vi.fn();
const field = () => screen.getByLabelText('Name') as HTMLInputElement;
const type = (value: string) => fireEvent.change(field(), { target: { value } });
const pause = () => act(() => vi.advanceTimersByTime(FILTER_COMMIT_DELAY_MS));

const element = (value: string, extra: Partial<Parameters<typeof FilterInput>[0]> = {}) => (
  <FilterInput aria-label="Name" value={value} onCommit={onCommit} {...extra} />
);

describe('FilterInput', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    onCommit.mockReset();
  });
  afterEach(() => vi.useRealTimers());

  it('commits the trimmed text once the typing pauses', () => {
    render(element(''));
    type(' e');
    type(' etl ');
    expect(onCommit).not.toHaveBeenCalled();
    pause();
    expect(onCommit.mock.calls).toEqual([['etl']]);
    expect(field()).toHaveValue(' etl ');
  });

  it('commits at once on Enter, on blur and when it is cleared', () => {
    render(element(''));
    type('a');
    fireEvent.keyDown(field(), { key: 'Enter', keyCode: 13 });
    expect(onCommit).toHaveBeenLastCalledWith('a');
    type('ab');
    fireEvent.blur(field());
    expect(onCommit).toHaveBeenLastCalledWith('ab');
    type('');
    expect(onCommit).toHaveBeenLastCalledWith('');
    pause();
    expect(onCommit).toHaveBeenCalledTimes(3);
  });

  it('does not commit an unchanged value, which would reset the page', () => {
    render(element('etl'));
    fireEvent.blur(field());
    type('etl ');
    pause();
    expect(onCommit).not.toHaveBeenCalled();
  });

  it('keeps what is typed while an earlier commit reaches the URL', () => {
    const { rerender } = render(element(''));
    type('ab');
    pause();
    type('abc');
    rerender(element('ab'));
    expect(field()).toHaveValue('abc');
    pause();
    expect(onCommit).toHaveBeenLastCalledWith('abc');
  });

  it('follows a value that changed elsewhere', () => {
    const { rerender } = render(element('etl'));
    rerender(element(''));
    expect(field()).toHaveValue('');
    rerender(element('billing'));
    expect(field()).toHaveValue('billing');
  });

  it('flags a value that is not valid, keeps the text and drops the filter', () => {
    render(element('42', { isValid: (v) => /^\d+$/.test(v), invalidMessage: 'Not a number' }));
    type('4x');
    expect(field()).not.toHaveAttribute('aria-invalid');
    pause();
    expect(onCommit.mock.calls).toEqual([['']]);
    expect(field()).toHaveValue('4x');
    expect(field()).toHaveAttribute('aria-invalid', 'true');
    expect(field()).toHaveAccessibleDescription('Not a number');
    expect(screen.getByRole('alert')).toHaveTextContent('Not a number');
    type('43');
    pause();
    expect(field()).not.toHaveAttribute('aria-invalid');
    expect(onCommit).toHaveBeenLastCalledWith('43');
  });

  it('shows the reason while the field has the focus, not only to a mouse', () => {
    render(element('', { isValid: () => false, invalidMessage: 'Not a number' }));
    fireEvent.focus(field());
    type('x');
    pause();
    expect(screen.getByRole('tooltip')).toHaveTextContent('Not a number');
  });

  it('turns a pasted control character into a space', () => {
    render(element(''));
    type('a\tb');
    pause();
    expect(onCommit).toHaveBeenCalledWith('a b');
  });

  it('does not commit after it is gone', () => {
    const { unmount } = render(element('', { search: true }));
    type('a');
    unmount();
    pause();
    expect(onCommit).not.toHaveBeenCalled();
  });
});
