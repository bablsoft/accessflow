import type { Extension } from '@codemirror/state';
import { EditorView } from '@codemirror/view';

/** The accessible name of a CodeMirror editor, and the element that describes it. */
export const editorLabel = (label: string, describedBy?: string): Extension =>
  EditorView.contentAttributes.of({
    'aria-label': label,
    ...(describedBy ? { 'aria-describedby': describedBy } : {}),
  });
