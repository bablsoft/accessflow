import type { MenuProps } from 'antd';
import type { TFunction } from 'i18next';
import { DOCS_BASE_URL } from '@/config/docs';
import { shortcutHint } from '@/shortcuts/definitions';

export interface HelpMenuContext {
  t: TFunction;
  /** Whether the organization has the help assistant switched on. */
  assistantEnabled: boolean;
  /** Whether the welcome card has anything to say to this user, and can be brought back. */
  welcomeAvailable: boolean;
  showWelcome: () => void;
  openShortcuts: () => void;
  openAssistant: () => void;
}

/** The entries of the top-bar Help menu, in order. */
export function buildHelpMenuItems({
  t,
  assistantEnabled,
  welcomeAvailable,
  showWelcome,
  openShortcuts,
  openAssistant,
}: HelpMenuContext): NonNullable<MenuProps['items']> {
  return [
    ...(welcomeAvailable
      ? [{ key: 'getting-started', label: t('help_menu.getting_started'), onClick: showWelcome }]
      : []),
    {
      key: 'documentation',
      label: (
        <a href={DOCS_BASE_URL} target="_blank" rel="noopener noreferrer">
          {t('help_menu.documentation')}
        </a>
      ),
      // The keyboard focus is on the menu item, so Enter does not reach the link inside it. Neither
      // does a click that assistive technology sends to the item.
      onClick: ({ domEvent }) => {
        if (domEvent.type === 'keydown' || !(domEvent.target as Element).closest('a')) {
          window.open(DOCS_BASE_URL, '_blank', 'noopener,noreferrer');
        }
      },
    },
    {
      key: 'shortcuts',
      className: 'hide-mobile',
      label: t('help_menu.shortcuts'),
      extra: (
        <span className="kbd" aria-hidden>
          {shortcutHint('help.shortcuts')}
        </span>
      ),
      onClick: openShortcuts,
    },
    ...(assistantEnabled
      ? [{ key: 'assistant', label: t('help_menu.ask_assistant'), onClick: openAssistant }]
      : []),
  ];
}
