import { afterEach, describe, expect, it, vi } from 'vitest';
import { ignoreHeldEnter, rememberFocusPlace } from './focus';

const byId = (id: string) => {
  const el = document.getElementById(id);
  if (!el) throw new Error(`no #${id}`);
  return el;
};

/** Focuses `control`, removes `gone`, and returns the id of what has the focus then. */
function remove(control: string, gone = control): string {
  byId(control).focus();
  const restore = rememberFocusPlace(byId(control));
  byId(gone).remove();
  restore();
  return document.activeElement?.id ?? '';
}

afterEach(() => {
  document.body.innerHTML = '';
});

describe('rememberFocusPlace', () => {
  it('takes the next button of a bar, past a disabled one, else the previous one', () => {
    document.body.innerHTML = `
      <div><button class="btn" id="a"></button><button class="btn" id="b"></button>
      <button class="btn" id="c" disabled></button><button class="btn" id="d"></button></div>`;
    expect(remove('b')).toBe('d');
    expect(remove('d')).toBe('a');
  });

  it('takes the first control of the next row, or the row itself when it is one', () => {
    document.body.innerHTML = `
      <table><tbody>
        <tr class="row" id="r1"><td><button id="b1"></button></td></tr>
        <tr class="row"><td><span tabindex="-1"></span><a href="#x" id="a2"></a><button></button></td></tr>
      </tbody></table>
      <div class="card" id="c1"><button id="b3"></button></div>
      <div class="card" id="c2" tabindex="0"><button></button></div>`;
    expect(remove('b1', 'r1')).toBe('a2');
    expect(remove('b3', 'c1')).toBe('c2');
  });

  it('takes the area around it when what is beside it is of another kind', () => {
    document.body.innerHTML = `
      <main id="main-content" tabindex="-1">
        <div class="filters"><button></button></div>
        <section id="panel" tabindex="0"><p class="hint"><a href="#x"></a></p>
          <div class="list" id="list"><button id="b"></button></div></section>
      </main>`;
    expect(remove('b', 'list')).toBe('panel');
  });

  it('takes the page when nothing around it is left', () => {
    document.body.innerHTML = `
      <main id="main-content" tabindex="-1"></main><div id="drawer"><button id="b"></button></div>`;
    expect(remove('b', 'drawer')).toBe('main-content');
  });

  it('leaves the focus on the page when there is no place for it', () => {
    document.body.innerHTML = '<div><button id="b"></button></div>';
    expect(remove('b')).toBe('');
    expect(document.body).toHaveFocus();
  });

  it('does nothing when something has the focus, or when the control is still there', () => {
    document.body.innerHTML = '<div><button class="x" id="a"></button><button class="x" id="b"></button></div><input id="i" />';
    const restore = rememberFocusPlace(byId('a'));
    restore();
    expect(document.body).toHaveFocus();
    byId('a').remove();
    byId('i').focus();
    restore();
    expect(byId('i')).toHaveFocus();
  });
});

describe('ignoreHeldEnter', () => {
  /** True when the browser would act on the key. */
  const down = (key: string, repeat = false) =>
    document.body.dispatchEvent(new KeyboardEvent('keydown', { key, repeat, bubbles: true, cancelable: true }));

  it('cancels repeated Enters only, and only until the key is released', () => {
    ignoreHeldEnter();
    expect(down('Enter', true)).toBe(false);
    expect(down('ArrowDown', true)).toBe(true);
    expect(down('Enter', true)).toBe(false);
    document.body.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', bubbles: true }));
    expect(down('Enter', true)).toBe(true);
  });

  it('keeps the repeats from a control that handles the key itself', () => {
    document.body.innerHTML = '<table><tbody><tr tabindex="0" id="row"></tr></tbody></table>';
    const activate = vi.fn();
    byId('row').addEventListener('keydown', activate);
    ignoreHeldEnter();
    byId('row').dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', repeat: true, bubbles: true }));
    expect(activate).not.toHaveBeenCalled();
    byId('row').dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    expect(activate).toHaveBeenCalledTimes(1);
  });

  it('ends with the next key press', () => {
    ignoreHeldEnter();
    expect(down('Enter')).toBe(true);
    expect(down('Enter', true)).toBe(true);
  });
});
