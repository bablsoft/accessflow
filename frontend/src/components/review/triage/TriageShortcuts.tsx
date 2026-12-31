import { QuestionCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { useShortcutSheet } from '@/shortcuts/useShortcut';

/** The "?" control next to a review queue: opens the keyboard-shortcut cheat sheet. */
export function TriageShortcuts() {
  const { t } = useTranslation();
  const { setOpen } = useShortcutSheet();
  return (
    <button
      {...tourAnchor('reviews-shortcuts')}
      type="button"
      className="af-icon-btn"
      aria-label={t('reviews.shortcuts.title')}
      aria-haspopup="dialog"
      onClick={() => setOpen(true)}
    >
      <QuestionCircleOutlined />
    </button>
  );
}
