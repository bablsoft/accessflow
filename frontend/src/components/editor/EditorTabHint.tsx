import { useTranslation } from 'react-i18next';

/** Says how the keyboard leaves a code editor, where Tab indents (WCAG 2.1.2). */
export function EditorTabHint({ id }: { id: string }) {
  const { t } = useTranslation();
  return (
    <div id={id} className="u-text-2xs u-fg-muted u-mt-1">
      {t('editor.tab_hint')}
    </div>
  );
}
