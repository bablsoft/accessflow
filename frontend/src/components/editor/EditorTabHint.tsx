import { useTranslation } from 'react-i18next';

interface EditorTabHintProps {
  id: string;
  /** When false the hint is for screen readers only, as the description of the editor. */
  visible?: boolean;
}

/** Says how the keyboard leaves a code editor, where Tab indents (WCAG 2.1.2). */
export function EditorTabHint({ id, visible = true }: EditorTabHintProps) {
  const { t } = useTranslation();
  return (
    <div id={id} className={visible ? 'u-text-2xs u-fg-muted u-mt-1' : 'u-sr-only'}>
      {t('editor.tab_hint')}
    </div>
  );
}
