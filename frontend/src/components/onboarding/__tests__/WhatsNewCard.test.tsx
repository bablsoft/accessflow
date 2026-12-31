import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import '@/i18n';
import type { WhatsNewRelease } from '@/config/whatsNew';
import { WhatsNewContext } from '../whatsNewContext';

const { welcome } = vi.hoisted(() => ({ welcome: { visible: false, checked: true } }));

vi.mock('@/hooks/useGettingStarted', () => ({ useGettingStarted: () => welcome }));

const { WhatsNewCard } = await import('../WhatsNewCard');

const RELEASE: WhatsNewRelease = {
  version: '2.11.0',
  items: [{ id: 'guided_tours' }, { id: 'getting_started' }, { id: 'help_menu' }, { id: 'fourth' }],
};

const markSeen = vi.fn();
const openWhatsNew = vi.fn();

function renderCard(unseen: WhatsNewRelease[]) {
  render(
    <main id="main-content" tabIndex={-1}>
      <WhatsNewContext.Provider value={{ unseen, releases: unseen, markSeen, openWhatsNew }}>
        <WhatsNewCard />
      </WhatsNewContext.Provider>
    </main>,
  );
  return screen.queryByRole('region', { name: "What's new in 2.11.0" });
}

describe('WhatsNewCard', () => {
  beforeEach(() => {
    welcome.visible = false;
    welcome.checked = true;
    markSeen.mockReset();
    openWhatsNew.mockReset();
  });

  it('shows the first three items of the newest unseen release', () => {
    const card = within(renderCard([RELEASE, { version: '2.10.0', items: [{ id: 'older' }] }])!);
    expect(card.getByRole('heading', { level: 2 })).toHaveTextContent("What's new in 2.11.0");
    expect(card.getAllByRole('listitem')).toHaveLength(3);
    expect(card.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual([
      'Guided tours',
      'Getting started',
      'A Help menu',
    ]);
    expect(card.getByText(/Short tours of the main pages/)).toBeInTheDocument();
  });

  it.each([
    ['nothing is unseen', [], false, true],
    ['the welcome card is there', [RELEASE], true, true],
    ['it is not known whether the welcome card will be there', [RELEASE], false, false],
  ])('stays away while %s', (_when, unseen, visible, checked) => {
    Object.assign(welcome, { visible, checked });
    expect(renderCard(unseen)).toBeNull();
  });

  it('marks the release seen with Got it, and leaves the focus on the page', () => {
    renderCard([RELEASE]);
    fireEvent.click(screen.getByRole('button', { name: 'Got it' }));
    expect(markSeen).toHaveBeenCalledOnce();
    expect(openWhatsNew).not.toHaveBeenCalled();
    expect(screen.getByRole('main')).toHaveFocus();
  });

  it('opens the panel with See everything', () => {
    renderCard([RELEASE]);
    fireEvent.click(screen.getByRole('button', { name: 'See everything' }));
    expect(openWhatsNew).toHaveBeenCalledOnce();
  });
});
