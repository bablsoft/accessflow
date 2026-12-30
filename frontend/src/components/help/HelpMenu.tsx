import { useRef, useState } from 'react';
import { QuestionCircleOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { Dropdown, type MenuProps } from 'antd';
import { useTranslation } from 'react-i18next';
import { fetchHelpChatAvailability, helpChatKeys } from '@/api/helpChat';
import { normalizeKey } from '@/shortcuts/definitions';
import { useShortcutSheet } from '@/shortcuts/useShortcut';
import { usePreferencesStore } from '@/store/preferencesStore';
import { buildHelpMenuItems } from './helpMenuItems';

/** The top-bar Help menu (#1469), offered to every signed-in user. */
export function HelpMenu() {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const { setOpen: setShortcutsOpen } = useShortcutSheet();
  const setHelpChatOpen = usePreferencesStore((s) => s.setHelpChatOpen);

  // The entry `HelpChatLauncher` reads, with the same options, so the two share one request.
  const { data: availability } = useQuery({
    queryKey: helpChatKeys.availability(),
    queryFn: fetchHelpChatAvailability,
    staleTime: 5 * 60_000,
  });

  const items = buildHelpMenuItems({
    t,
    assistantEnabled: availability?.enabled === true,
    openShortcuts: () => setShortcutsOpen(true),
    openAssistant: () => setHelpChatOpen(true),
  });

  // The menu hides with the focus still in it, so the focus goes back to the button. A dialog that
  // an entry opens returns it there too.
  const onOpenChange = (next: boolean) => {
    setOpen(next);
    if (!next && document.activeElement?.closest('[role="menu"]')) buttonRef.current?.focus();
  };

  // The focus has moved on by the time the browser acts on the Enter that chose an entry. It would
  // press the button, or the close button of the dialog that just opened.
  const onClick: MenuProps['onClick'] = ({ domEvent }) => {
    if (domEvent.type === 'keydown') domEvent.preventDefault();
  };

  // The shortcuts are off inside a menu, but this one shows the `?` next to its entry.
  const onKeyDown: MenuProps['onKeyDown'] = (event) => {
    if (normalizeKey(event.key) !== '?') return;
    event.preventDefault();
    onOpenChange(false);
    setShortcutsOpen(true);
  };

  return (
    <Dropdown
      open={open}
      menu={{ items, onClick, onKeyDown }}
      trigger={['click']}
      placement="bottomRight"
      onOpenChange={onOpenChange}
      // Without it the focus stays on the button, and the arrow keys and Enter do nothing.
      autoFocus
    >
      <button
        ref={buttonRef}
        type="button"
        className="af-icon-btn"
        aria-label={t('help_menu.open')}
        aria-haspopup="menu"
        aria-expanded={open}
        title={t('help_menu.open')}
      >
        <QuestionCircleOutlined />
      </button>
    </Dropdown>
  );
}
