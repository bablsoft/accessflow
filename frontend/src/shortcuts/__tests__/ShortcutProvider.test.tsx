import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { useEffect } from 'react';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { ShortcutId } from '../definitions';
import type { ShortcutHandler } from '../shortcutStore';
import { ShortcutProvider } from '../ShortcutProvider';
import { useRegisteredShortcuts, useShortcut } from '../useShortcut';

function Use({ id, run, enabled, listed }: {
  id: ShortcutId;
  run: ShortcutHandler;
  enabled?: boolean;
  listed?: boolean;
}) {
  useShortcut(id, run, { enabled, listed });
  return null;
}

/** True when the key press was taken, i.e. its default was prevented. */
const press = (key: string, init: KeyboardEventInit = {}, target: Window | Element = window) =>
  !fireEvent.keyDown(target, { key, ...init });

function addModal() {
  const modal = document.createElement('div');
  modal.className = 'ant-modal-wrap';
  document.body.appendChild(modal);
  return modal;
}

afterEach(() => {
  vi.useRealTimers();
  usePreferencesStore.setState({ characterShortcuts: true });
  document.querySelectorAll('.ant-modal-wrap').forEach((el) => el.remove());
});

describe('ShortcutProvider', () => {
  it('runs a registered handler and takes the key, and leaves every other key alone', () => {
    const run = vi.fn();
    const { unmount } = render(<ShortcutProvider><Use id="review.approve" run={run} /></ShortcutProvider>);
    expect(press('a')).toBe(true);
    expect(run).toHaveBeenCalledTimes(1);
    expect(press('r')).toBe(false);
    expect(press('x')).toBe(false);
    unmount();
    expect(press('a')).toBe(false);
    expect(run).toHaveBeenCalledTimes(1);
  });

  it('leaves the key alone when the handler declines it', () => {
    render(<ShortcutProvider><Use id="review.open" run={() => false} /></ShortcutProvider>);
    expect(press('Enter')).toBe(false);
  });

  it('repeats a held key only for moving the selection', () => {
    const next = vi.fn();
    const approve = vi.fn();
    render(
      <ShortcutProvider>
        <Use id="review.next" run={next} />
        <Use id="review.approve" run={approve} />
      </ShortcutProvider>,
    );
    for (const key of ['j', 'a']) {
      press(key);
      press(key, { repeat: true });
    }
    expect(next).toHaveBeenCalledTimes(2);
    expect(approve).toHaveBeenCalledTimes(1);
  });

  it('leaves every single-character key alone once they are switched off (#1513)', () => {
    const character = vi.fn();
    const other = vi.fn();
    render(
      <ShortcutProvider>
        <Use id="review.approve" run={character} />
        <Use id="help.shortcuts" run={character} />
        <Use id="palette.open_slash" run={character} />
        <Use id="nav.queries" run={character} />
        <Use id="review.next" run={other} />
        <Use id="review.open" run={other} />
        <Use id="editor.submit" run={other} />
      </ShortcutProvider>,
    );
    usePreferencesStore.setState({ characterShortcuts: false });
    for (const key of ['a', 'A', '?', '/', 'j', 'g', 'q']) expect(press(key), key).toBe(false);
    expect(character).not.toHaveBeenCalled();
    expect(other).not.toHaveBeenCalled();
    expect(press('ArrowDown')).toBe(true);
    expect(press('Enter')).toBe(true);
    expect(press('Enter', { ctrlKey: true })).toBe(true);
    expect(other).toHaveBeenCalledTimes(3);

    usePreferencesStore.setState({ characterShortcuts: true });
    expect(press('a')).toBe(true);
  });

  it('ignores plain keys, but not chords, while typing', () => {
    const plain = vi.fn();
    const chord = vi.fn();
    render(
      <ShortcutProvider>
        <Use id="help.shortcuts" run={plain} />
        <Use id="nav.queries" run={plain} />
        <Use id="editor.submit" run={chord} />
        <input aria-label="field" />
        <div data-testid="code" contentEditable suppressContentEditableWarning />
      </ShortcutProvider>,
    );
    for (const field of [screen.getByLabelText('field'), screen.getByTestId('code')]) {
      expect(press('?', {}, field)).toBe(false);
      press('g', {}, field);
      press('q', {}, field);
      expect(press('Enter', { ctrlKey: true }, field)).toBe(true);
    }
    expect(plain).not.toHaveBeenCalled();
    expect(chord).toHaveBeenCalledTimes(2);
  });

  it('takes a chord before the focused editor sees it', () => {
    const inner = vi.fn();
    function Editor() {
      useEffect(() => {
        const el = document.getElementById('code')!;
        el.addEventListener('keydown', inner);
        return () => el.removeEventListener('keydown', inner);
      }, []);
      return <div id="code" />;
    }
    render(<ShortcutProvider><Editor /><Use id="editor.submit" run={vi.fn()} /></ShortcutProvider>);
    press('Enter', { ctrlKey: true }, document.getElementById('code')!);
    expect(inner).not.toHaveBeenCalled();
    press('Enter', {}, document.getElementById('code')!);
    expect(inner).toHaveBeenCalledTimes(1);
  });

  it('gives a menu or tab list that handles the key the first say', () => {
    const next = vi.fn();
    render(
      <ShortcutProvider>
        <Use id="review.next" run={next} />
        <button type="button" onKeyDown={(e) => { if (e.key === 'ArrowDown') e.preventDefault(); }}>
          tab
        </button>
      </ShortcutProvider>,
    );
    press('ArrowDown', {}, screen.getByText('tab'));
    expect(next).not.toHaveBeenCalled();
    press('j', {}, screen.getByText('tab'));
    expect(next).toHaveBeenCalledTimes(1);
  });

  it('is silent inside a menu, except for chords', () => {
    const plain = vi.fn();
    const chord = vi.fn();
    render(
      <ShortcutProvider>
        <Use id="review.approve" run={plain} />
        <Use id="nav.queries" run={plain} />
        <Use id="palette.open" run={chord} />
        <ul role="menu"><li role="menuitem" tabIndex={-1}>entry</li></ul>
      </ShortcutProvider>,
    );
    const entry = screen.getByText('entry');
    for (const key of ['a', 'g', 'q']) expect(press(key, {}, entry)).toBe(false);
    expect(plain).not.toHaveBeenCalled();
    press('k', { ctrlKey: true }, entry);
    expect(chord).toHaveBeenCalledTimes(1);
  });

  it('is silent while a modal is open, except for the command palette', () => {
    const other = vi.fn();
    const palette = vi.fn();
    render(
      <ShortcutProvider>
        <Use id="editor.submit" run={other} />
        <Use id="review.approve" run={other} />
        <Use id="palette.open" run={palette} />
      </ShortcutProvider>,
    );
    const modal = addModal();
    press('a');
    press('Enter', { ctrlKey: true });
    expect(other).not.toHaveBeenCalled();
    press('k', { ctrlKey: true });
    expect(palette).toHaveBeenCalledTimes(1);
    modal.style.display = 'none';
    press('a');
    press('Enter', { ctrlKey: true });
    expect(other).toHaveBeenCalledTimes(2);
  });

  it('calls the most recently mounted handler, and the earlier one once that is gone', () => {
    const first = vi.fn();
    const second = vi.fn();
    const tree = (both: boolean) => (
      <ShortcutProvider>
        <Use id="review.next" run={first} />
        {both && <Use id="review.next" run={second} />}
      </ShortcutProvider>
    );
    const { rerender } = render(tree(true));
    press('j');
    expect(first).not.toHaveBeenCalled();
    expect(second).toHaveBeenCalledTimes(1);
    rerender(tree(false));
    press('j');
    expect(first).toHaveBeenCalledTimes(1);
    expect(second).toHaveBeenCalledTimes(1);
  });

  it('calls the handler of the latest render', () => {
    const before = vi.fn();
    const after = vi.fn();
    const tree = (run: ShortcutHandler) => <ShortcutProvider><Use id="review.next" run={run} /></ShortcutProvider>;
    const { rerender } = render(tree(before));
    rerender(tree(after));
    press('j');
    expect(before).not.toHaveBeenCalled();
    expect(after).toHaveBeenCalledTimes(1);
  });

  it('reports the shortcuts in use, without the disabled and the unlisted ones', () => {
    const run = vi.fn();
    const Listed = () => <output>{[...useRegisteredShortcuts()].join(' ')}</output>;
    render(
      <ShortcutProvider>
        <Use id="editor.submit" run={run} />
        <Use id="editor.analyze" run={run} listed={false} />
        <Use id="editor.dry_run" run={run} enabled={false} />
        <Listed />
      </ShortcutProvider>,
    );
    expect(screen.getByRole('status')).toHaveTextContent(/^editor\.submit$/);
    expect(press('Enter', { ctrlKey: true, shiftKey: true })).toBe(true);
    expect(press('Enter', { altKey: true })).toBe(false);
    expect(run).toHaveBeenCalledTimes(1);
  });

  it('does nothing without the provider', () => {
    const run = vi.fn();
    render(<Use id="review.next" run={run} />);
    press('j');
    expect(run).not.toHaveBeenCalled();
  });
});

describe('ShortcutProvider — sequences', () => {
  const setup = () => {
    const nav = vi.fn();
    const approve = vi.fn();
    render(
      <ShortcutProvider>
        <Use id="nav.dashboard" run={nav} />
        <Use id="review.approve" run={approve} />
      </ShortcutProvider>,
    );
    return { nav, approve };
  };

  it('runs on the second key and never takes the first', () => {
    const { nav } = setup();
    expect(press('g')).toBe(false);
    expect(nav).not.toHaveBeenCalled();
    expect(press('d')).toBe(true);
    expect(nav).toHaveBeenCalledTimes(1);
    press('d');
    expect(nav).toHaveBeenCalledTimes(1);
  });

  it('forgets the first key after a second', () => {
    vi.useFakeTimers();
    const { nav, approve } = setup();
    press('g');
    act(() => { vi.advanceTimersByTime(999); });
    press('d');
    expect(nav).toHaveBeenCalledTimes(1);
    press('g');
    act(() => { vi.advanceTimersByTime(1001); });
    press('d');
    expect(nav).toHaveBeenCalledTimes(1);
    press('a');
    expect(approve).toHaveBeenCalledTimes(1);
  });

  it('spends the second key even when the sequence leads nowhere', () => {
    const { nav, approve } = setup();
    // `g a` is defined but has no handler here; `g x` is not defined at all.
    press('g');
    expect(press('a')).toBe(false);
    press('g');
    press('x');
    expect(approve).not.toHaveBeenCalled();
    expect(nav).not.toHaveBeenCalled();
    press('a');
    expect(approve).toHaveBeenCalledTimes(1);
  });

  it('does not approve while the second key is held, or after a doubled first key', () => {
    const { nav, approve } = setup();
    press('g');
    press('a');
    press('a', { repeat: true });
    press('g');
    press('g');
    press('a');
    expect(approve).not.toHaveBeenCalled();
    press('g');
    press('g');
    press('d');
    expect(nav).toHaveBeenCalledTimes(1);
  });

  it('is cancelled by a registered chord', () => {
    const { nav } = setup();
    press('g');
    press('k', { metaKey: true });
    press('d');
    expect(nav).not.toHaveBeenCalled();
  });

  it('is cancelled by a chord, but not by Shift or a held first key', () => {
    const { nav } = setup();
    press('g');
    press('c', { ctrlKey: true });
    press('d');
    expect(nav).not.toHaveBeenCalled();
    press('G', { shiftKey: true });
    press('g', { repeat: true });
    press('Shift', { shiftKey: true });
    press('D', { shiftKey: true });
    expect(nav).toHaveBeenCalledTimes(1);
  });
});
