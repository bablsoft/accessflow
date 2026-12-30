import { Fragment } from 'react';
import { Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatKeys, SHORTCUT_DEFINITIONS, type ShortcutGroup, type ShortcutKeys } from './definitions';
import { useRegisteredShortcuts, useShortcut, useShortcutSheet } from './useShortcut';
import './shortcuts.css';

const GROUPS: readonly { group: ShortcutGroup; page?: boolean }[] = [
  { group: 'global' },
  { group: 'navigation' },
  { group: 'review', page: true },
  { group: 'editor', page: true },
];

function Keys({ keys }: { keys: ShortcutKeys }) {
  const { t } = useTranslation();
  const separator = 'sequence' in keys ? t('shortcuts.then') : t('shortcuts.or');
  return formatKeys(keys).map((label, index) => (
    <Fragment key={label}>
      {index > 0 && <span className="af-shortcuts-separator">{separator}</span>}
      <kbd className="kbd">{label}</kbd>
    </Fragment>
  ));
}

/** The `?` cheat sheet: exactly the shortcuts that work on the page it is opened on. */
export function ShortcutCheatSheet() {
  const { t } = useTranslation();
  const { open, setOpen } = useShortcutSheet();
  const registered = useRegisteredShortcuts();
  useShortcut('help.shortcuts', () => setOpen(true));

  return (
    <Modal
      open={open}
      onCancel={() => setOpen(false)}
      title={t('shortcuts.title')}
      footer={null}
      destroyOnHidden
    >
      {GROUPS.map(({ group, page }) => {
        const rows = SHORTCUT_DEFINITIONS.filter((d) => d.group === group && registered.has(d.id));
        if (rows.length === 0) return null;
        return (
          <section key={group} className="af-shortcuts-group">
            <div className="af-shortcuts-heading">
              <h2>{t(`shortcuts.group_${group}`)}</h2>
              {page && <span className="af-shortcuts-page">{t('shortcuts.on_this_page')}</span>}
            </div>
            <dl className="af-shortcuts-list">
              {rows.map((d) => (
                <div key={d.id}>
                  <dt>{t(d.labelKey)}</dt>
                  <dd><Keys keys={d.keys} /></dd>
                </div>
              ))}
            </dl>
          </section>
        );
      })}
    </Modal>
  );
}
