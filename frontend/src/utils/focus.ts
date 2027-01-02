const CONTROLS = 'a[href], button, input, select, textarea, [tabindex]';

/**
 * Call it when a keydown has just moved the focus. A held Enter repeats, and the repeat would press
 * the control the focus moved to. Lasts until the key is released.
 */
export function ignoreHeldEnter(): void {
  const stop = () => {
    window.removeEventListener('keydown', onKeyDown, true);
    window.removeEventListener('keyup', stop, true);
  };
  const onKeyDown = (e: KeyboardEvent) => {
    if (!e.repeat) {
      stop();
    } else if (e.key === 'Enter') {
      e.preventDefault();
      // A clickable row handles the key itself, whether or not it was cancelled.
      e.stopPropagation();
    }
  };
  window.addEventListener('keydown', onKeyDown, true);
  window.addEventListener('keyup', stop, true);
}

/** False for a control the browser will not focus: a disabled or hidden one. */
function takeFocus(element: HTMLElement): boolean {
  element.focus();
  return document.activeElement === element;
}

function focusFirstControl(element: Element): boolean {
  const controls = [element, ...element.querySelectorAll(CONTROLS)];
  return controls.some(
    (control) => control instanceof HTMLElement && control.tabIndex >= 0 && takeFocus(control),
  );
}

/** The siblings of the same kind (rows, cards, buttons of one bar): those after it, then before. */
function neighbours(element: Element): Element[] {
  const siblings = [...(element.parentElement?.children ?? [])];
  const index = siblings.indexOf(element);
  return [...siblings.slice(index + 1), ...siblings.slice(0, index).reverse()].filter((sibling) =>
    [...sibling.classList].some((name) => element.classList.contains(name)),
  );
}

/**
 * For a focused control that is about to be removed. Call it while the control is still in the
 * document, and the function it returns once it is gone: that moves the focus to what took its
 * place (the next row, card or button, else the previous one), or else to the nearest area around
 * it that can take the focus. Does nothing when something has the focus already.
 */
export function rememberFocusPlace(control: HTMLElement): () => void {
  const path: { element: Element; neighbours: Element[] }[] = [];
  for (let el: Element | null = control; el && el !== document.body; el = el.parentElement) {
    path.push({ element: el, neighbours: neighbours(el) });
  }
  return () => {
    if (document.activeElement && document.activeElement !== document.body) return;
    const removed = path.filter(({ element }) => !element.isConnected);
    const top = removed.at(-1);
    if (!top) return;
    ignoreHeldEnter();
    if (top.neighbours.some(focusFirstControl)) return;
    const around = path
      .slice(removed.length)
      .map(({ element }) => element)
      .concat(document.getElementById('main-content') ?? []);
    around.some(
      (el) => el instanceof HTMLElement && el.hasAttribute('tabindex') && takeFocus(el),
    );
  };
}
