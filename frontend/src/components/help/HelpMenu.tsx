import { useMemo, useState } from 'react';
import { QuestionCircleOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { Badge, Dropdown, type MenuProps } from 'antd';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { fetchHelpChatAvailability, helpChatKeys } from '@/api/helpChat';
import { useWhatsNewPanel } from '@/components/onboarding/whatsNewContext';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { useAvailableTours, useTour } from '@/components/tour/useTour';
import { useOnboardingState } from '@/hooks/useOnboardingState';
import { normalizeKey } from '@/shortcuts/definitions';
import { useShortcutSheet } from '@/shortcuts/useShortcut';
import { useAuthStore } from '@/store/authStore';
import { usePreferencesStore } from '@/store/preferencesStore';
import { homePathForUser } from '@/utils/homePath';
import { resolvePersonas } from '@/utils/personas';
import { buildHelpMenuItems } from './helpMenuItems';

/** The top-bar Help menu (#1469), offered to every signed-in user. */
export function HelpMenu() {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  // State rather than a ref, because the entries below are built while rendering.
  const [button, setButton] = useState<HTMLButtonElement | null>(null);
  const { setOpen: setShortcutsOpen } = useShortcutSheet();
  const setHelpChatOpen = usePreferencesStore((s) => s.setHelpChatOpen);
  const characterShortcuts = usePreferencesStore((s) => s.characterShortcuts);

  // The entry `HelpChatLauncher` reads, with the same options, so the two share one request.
  const { data: availability } = useQuery({
    queryKey: helpChatKeys.availability(),
    queryFn: fetchHelpChatAvailability,
    staleTime: 5 * 60_000,
  });

  // The card is on the dashboard, so it is offered to everyone who lands there. That includes a
  // reviewer whose sidebar has no Dashboard entry.
  const navigate = useNavigate();
  const user = useAuthStore((s) => s.user);
  const { ready, restoreWelcome } = useOnboardingState();
  const hasWelcome = useMemo(
    () =>
      user !== null &&
      homePathForUser(user) === '/dashboard' &&
      Object.values(resolvePersonas(user, t)).some(Boolean),
    [user, t],
  );

  const { pathname } = useLocation();
  const tours = useAvailableTours();
  const { startTour } = useTour();
  const { unseen, openWhatsNew } = useWhatsNewPanel();
  const hasNews = unseen.length > 0;
  const label = t(hasNews ? 'help_menu.open_with_news' : 'help_menu.open');

  const items = buildHelpMenuItems({
    t,
    welcomeAvailable: ready && hasWelcome,
    showWelcome: () => {
      restoreWelcome();
      navigate('/dashboard');
    },
    tours,
    pathname,
    startTour: (id) => startTour(id, button),
    assistantEnabled: availability?.enabled === true,
    openWhatsNew,
    characterShortcuts,
    openShortcuts: () => setShortcutsOpen(true),
    openAssistant: () => setHelpChatOpen(true),
  });

  // The menu hides with the focus still in it, so the focus goes back to the button. A dialog that
  // an entry opens returns it there too.
  const onOpenChange = (next: boolean) => {
    setOpen(next);
    if (!next && document.activeElement?.closest('[role="menu"]')) button?.focus();
  };

  // The focus has moved on by the time the browser acts on the Enter that chose an entry. It would
  // press the button, or the close button of the dialog that just opened.
  const onClick: MenuProps['onClick'] = ({ domEvent }) => {
    if (domEvent.type === 'keydown') domEvent.preventDefault();
  };

  // The shortcuts are off inside a menu, but this one shows the `?` next to its entry.
  const onKeyDown: MenuProps['onKeyDown'] = (event) => {
    if (!characterShortcuts || normalizeKey(event.key) !== '?') return;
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
        {...tourAnchor('topbar-help')}
        ref={setButton}
        type="button"
        className="af-icon-btn"
        aria-label={label}
        aria-haspopup="menu"
        aria-expanded={open}
        title={label}
      >
        <Badge dot={hasNews} color="var(--accent)" className="af-help-menu-badge">
          <QuestionCircleOutlined />
        </Badge>
      </button>
    </Dropdown>
  );
}
