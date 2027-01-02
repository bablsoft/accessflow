import type { MenuProps } from 'antd';
import type { TFunction } from 'i18next';
import { DOCS_BASE_URL } from '@/config/docs';
import type { TourDef } from '@/components/tour/tourRegistry';
import { shortcutHint } from '@/shortcuts/definitions';
import type { TourId } from '@/types/api';

export interface HelpMenuContext {
  t: TFunction;
  /** Whether the organization has the help assistant switched on. */
  assistantEnabled: boolean;
  /** Whether the welcome card has anything to say to this user, and can be brought back. */
  welcomeAvailable: boolean;
  showWelcome: () => void;
  /** The tours to offer to this user, none on a narrow screen. */
  tours: readonly TourDef[];
  pathname: string;
  startTour: (id: TourId) => void;
  openWhatsNew: () => void;
  /** Whether `?` opens the list: single-character shortcuts can be switched off. */
  characterShortcuts: boolean;
  openShortcuts: () => void;
  openAssistant: () => void;
}

/** The entries of the top-bar Help menu, in order. */
export function buildHelpMenuItems({
  t,
  assistantEnabled,
  welcomeAvailable,
  showWelcome,
  tours,
  pathname,
  startTour,
  openWhatsNew,
  characterShortcuts,
  openShortcuts,
  openAssistant,
}: HelpMenuContext): NonNullable<MenuProps['items']> {
  const here = tours.filter(({ route }) => route === pathname);
  const elsewhere = tours.filter(({ route }) => route !== pathname);
  return [
    ...(welcomeAvailable
      ? [{ key: 'getting-started', label: t('help_menu.getting_started'), onClick: showWelcome }]
      : []),
    ...(tours.length > 0
      ? [
          {
            type: 'group' as const,
            key: 'tours',
            label: t('help_menu.tours'),
            children: [...here, ...elsewhere].map((tour) => ({
              key: `tour-${tour.id}`,
              label: t(here.includes(tour) ? 'help_menu.tour_this_page' : `tour.${tour.id}.name`),
              onClick: () => startTour(tour.id),
            })),
          },
          { type: 'divider' as const },
        ]
      : []),
    { key: 'whats-new', label: t('help_menu.whats_new'), onClick: openWhatsNew },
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
      // The list also holds the switch that turns single keys back on, and `?` no longer opens it.
      className: characterShortcuts ? 'hide-mobile' : undefined,
      label: t('help_menu.shortcuts'),
      extra: characterShortcuts && (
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
