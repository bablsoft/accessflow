import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Button } from 'antd';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { Popconfirm, type PopconfirmProps } from '../Popconfirm';

const trigger = (name = 'Remove') => screen.getByRole('button', { name });
const cancel = () => screen.getByRole('button', { name: 'Keep' });
const ok = () => screen.getByRole('button', { name: 'Yes' });
const popup = () => screen.getByText('Sure?').closest('.ant-popconfirm');
/** At once: a fade never ends in jsdom, so this fails if there is one. */
const expectClosed = () => expect(popup()).toHaveClass('ant-popover-hidden');

/** As a browser does it: the click comes from the keydown, and the focus is on the trigger. */
function open(button = trigger()) {
  act(() => button.focus());
  fireEvent.click(button);
  return waitFor(() => expect(cancel()).toHaveFocus());
}

function renderOne(props: Partial<PopconfirmProps> = {}) {
  return render(
    <Popconfirm title="Sure?" okText="Yes" cancelText="Keep" {...props}>
      <Button>Remove</Button>
    </Popconfirm>,
  );
}

/** Rows that go away once they are confirmed, as after a refetch. */
function Rows({ names }: { names: string[] }) {
  const [rows, setRows] = useState(names);
  return (
    <main id="main-content" tabIndex={-1}>
      <ul>
        {rows.map((name) => (
          <li key={name} className="row">
            <Button>Edit {name}</Button>
            <Popconfirm
              title="Sure?"
              okText="Yes"
              cancelText="Keep"
              onConfirm={() => void Promise.resolve().then(() => act(() => setRows(rows.filter((r) => r !== name))))}
            >
              <Button>Remove {name}</Button>
            </Popconfirm>
          </li>
        ))}
      </ul>
    </main>
  );
}

describe('Popconfirm', () => {
  it('moves the focus to Cancel, which reads out the question, each time it opens', async () => {
    renderOne({ description: 'Gone for good.' });
    await open();
    expect(cancel()).toHaveAccessibleDescription('Sure? Gone for good.');

    fireEvent.click(cancel());
    await open();
  });

  it('describes Cancel by the title alone when there is no description', async () => {
    renderOne();
    await open();
    expect(cancel()).toHaveAccessibleDescription('Sure?');
  });

  it('gives the focus back to the trigger on Cancel', async () => {
    const onCancel = vi.fn();
    const onConfirm = vi.fn();
    const onOpenChange = vi.fn();
    renderOne({ onCancel, onConfirm, onOpenChange });
    await open();
    expect(onOpenChange).toHaveBeenLastCalledWith(true);

    fireEvent.click(cancel());
    expect(trigger()).toHaveFocus();
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onConfirm).not.toHaveBeenCalled();
    expect(onOpenChange).toHaveBeenLastCalledWith(false);
    expectClosed();
  });

  it('gives the focus back to the trigger on Escape', async () => {
    renderOne();
    await open();
    fireEvent.keyDown(cancel(), { key: 'Escape', keyCode: 27 });
    expect(trigger()).toHaveFocus();
    expectClosed();
  });

  it('gives the focus back on Escape after a click on the question took it away', async () => {
    renderOne();
    await open();
    act(() => cancel().blur());
    fireEvent.keyDown(document.body, { key: 'Escape', keyCode: 27 });
    expect(trigger()).toHaveFocus();
    expectClosed();
  });

  it('gives the focus back to the trigger when confirmed and it stays', async () => {
    const onConfirm = vi.fn();
    renderOne({ onConfirm });
    await open();
    act(() => ok().focus());
    fireEvent.click(ok());
    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(trigger()).toHaveFocus();
  });

  it('leaves the focus where onConfirm put it', async () => {
    render(<button type="button">Elsewhere</button>);
    const elsewhere = screen.getByRole('button', { name: 'Elsewhere' });
    renderOne({ onConfirm: () => elsewhere.focus() });
    await open();
    fireEvent.click(ok());
    expect(elsewhere).toHaveFocus();
    expectClosed();
  });

  it('is left with Tab from the last button and Shift+Tab from the first', async () => {
    const onOkKey = vi.fn();
    const onCancelKey = vi.fn();
    renderOne({ okButtonProps: { onKeyDown: onOkKey }, cancelButtonProps: { onKeyDown: onCancelKey } });

    await open();
    // Between the two buttons Tab is the browser's.
    expect(fireEvent.keyDown(cancel(), { key: 'Tab' })).toBe(true);
    expect(cancel()).toHaveFocus();
    act(() => ok().focus());
    expect(fireEvent.keyDown(ok(), { key: 'Tab', shiftKey: true })).toBe(true);
    expect(ok()).toHaveFocus();

    // Not cancelled: the browser moves on from the trigger.
    expect(fireEvent.keyDown(ok(), { key: 'Tab' })).toBe(true);
    expect(trigger()).toHaveFocus();
    expectClosed();

    await open();
    expect(fireEvent.keyDown(cancel(), { key: 'Tab', shiftKey: true })).toBe(false);
    expect(trigger()).toHaveFocus();
    expectClosed();
    expect(onOkKey).toHaveBeenCalledTimes(2);
    expect(onCancelKey).toHaveBeenCalledTimes(2);
  });

  it('ignores the repeats of a held Enter until it is released', async () => {
    renderOne();
    await open();
    expect(fireEvent.keyDown(cancel(), { key: 'Enter', repeat: true })).toBe(false);
    fireEvent.keyUp(cancel(), { key: 'Enter' });
    expect(fireEvent.keyDown(cancel(), { key: 'Enter' })).toBe(true);
  });

  it('works when the caller holds the open state', async () => {
    const onOpenChange = vi.fn();
    const afterOpenChange = vi.fn();
    const props = { title: 'Sure?', okText: 'Yes', cancelText: 'Keep', onOpenChange, afterOpenChange };
    const view = (isOpen: boolean) => (
      <Popconfirm {...props} open={isOpen}>
        <Button>Remove</Button>
      </Popconfirm>
    );
    const { rerender } = render(view(false));
    fireEvent.click(trigger());
    expect(onOpenChange).toHaveBeenLastCalledWith(true);
    expect(screen.queryByText('Sure?')).not.toBeInTheDocument();

    rerender(view(true));
    await waitFor(() => expect(cancel()).toHaveFocus());
    fireEvent.click(cancel());
    expect(onOpenChange).toHaveBeenLastCalledWith(false);
    expect(trigger()).toHaveFocus();
  });

  describe('when the trigger goes away', () => {
    it('moves the focus to the next row', async () => {
      render(<Rows names={['a', 'b', 'c']} />);
      await open(trigger('Remove b'));
      fireEvent.click(ok());
      await waitFor(() => expect(trigger('Edit c')).toHaveFocus());
    });

    it('moves the focus to the page after the last row', async () => {
      render(<Rows names={['a']} />);
      await open(trigger('Remove a'));
      fireEvent.click(ok());
      await waitFor(() => expect(screen.getByRole('main')).toHaveFocus());
    });

    it('hands the focus on when the popup is still open', async () => {
      const view = (shown: boolean) => (
        <main tabIndex={-1}>
          {shown && (
            <Popconfirm title="Sure?" okText="Yes" cancelText="Keep">
              <Button>Remove</Button>
            </Popconfirm>
          )}
        </main>
      );
      const { rerender } = render(view(true));
      await open();
      rerender(view(false));
      await waitFor(() => expect(screen.getByRole('main')).toHaveFocus());
    });

    it('does not touch a focus that is elsewhere', async () => {
      render(<button type="button">Elsewhere</button>);
      const { unmount } = renderOne();
      const elsewhere = screen.getByRole('button', { name: 'Elsewhere' });
      act(() => elsewhere.focus());
      unmount();
      await Promise.resolve();
      expect(elsewhere).toHaveFocus();
    });
  });
});
