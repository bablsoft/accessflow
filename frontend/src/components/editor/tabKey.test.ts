import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent } from '@testing-library/react';
import { EditorView } from '@codemirror/view';
import { tabKey } from './tabKey';

const KEY_CODES: Record<string, number> = { Tab: 9, Escape: 27, Shift: 16, x: 88 };
let view: EditorView;

const mount = () => {
  view = new EditorView({ doc: 'SELECT 1', extensions: [tabKey()], parent: document.body });
  return view.contentDOM;
};
/** True when the editor took the key, so that the browser does not act on it. */
const press = (key: string, init: KeyboardEventInit = {}) =>
  !fireEvent.keyDown(view.contentDOM, { key, keyCode: KEY_CODES[key], ...init });
const text = () => view.state.doc.toString();

describe('tabKey', () => {
  afterEach(() => {
    vi.useRealTimers();
    view.destroy();
  });

  it('indents with Tab and takes the indent back with Shift+Tab', () => {
    mount();
    expect(press('Tab')).toBe(true);
    expect(text()).toBe('  SELECT 1');
    expect(press('Tab', { shiftKey: true })).toBe(true);
    expect(text()).toBe('SELECT 1');
  });

  it.each([false, true])('leaves Tab to the browser after Escape, however late (shift: %s)', (shiftKey) => {
    vi.useFakeTimers();
    mount();
    press('Escape');
    vi.advanceTimersByTime(60_000);
    press('Shift');
    expect(press('Tab', { shiftKey })).toBe(false);
    expect(text()).toBe('SELECT 1');
  });

  it.each([
    ['another key', () => press('x')],
    ['a click in the editor', () => fireEvent.mouseDown(view.contentDOM)],
    ['leaving the editor', () => fireEvent.blur(view.contentDOM)],
  ])('indents again after %s', (_name, act) => {
    vi.useFakeTimers();
    mount();
    press('Escape');
    act();
    vi.advanceTimersByTime(3_000);
    expect(press('Tab')).toBe(true);
  });

  it('keeps the first Escape from a drawer around the editor, and lets the second through', () => {
    mount();
    const outside = vi.fn();
    window.addEventListener('keydown', outside);
    press('Escape');
    expect(outside).not.toHaveBeenCalled();
    press('Escape');
    expect(outside).toHaveBeenCalledTimes(1);
    window.removeEventListener('keydown', outside);
  });
});
