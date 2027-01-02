import { indentWithTab } from '@codemirror/commands';
import { EditorView, keymap } from '@codemirror/view';
import type { Extension } from '@codemirror/state';

const MODIFIERS = ['Shift', 'Control', 'Alt', 'Meta'];

/**
 * Tab indents, and Escape then Tab (or Shift+Tab) leaves the editor, as `EditorTabHint` says.
 * CodeMirror has such a way out of its own, but it lasts two seconds and does not open when the
 * Escape closed the list of suggestions. The first Escape also stays in the editor: it would
 * otherwise close the drawer around it. A second one gets through.
 */
export function tabKey(): Extension {
  let leaving = false;
  return [
    EditorView.domEventObservers({
      keydown: (event) => {
        if (event.key === 'Escape') {
          if (!leaving) event.stopPropagation();
          leaving = true;
        } else if (event.key !== 'Tab' && !MODIFIERS.includes(event.key)) {
          leaving = false;
        }
      },
      mousedown: () => {
        leaving = false;
      },
      blur: () => {
        leaving = false;
      },
    }),
    keymap.of([
      {
        key: 'Tab',
        run: (view) => !leaving && indentWithTab.run!(view),
        shift: (view) => !leaving && indentWithTab.shift!(view),
      },
    ]),
  ];
}
