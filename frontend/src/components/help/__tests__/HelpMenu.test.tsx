import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { TFunction } from 'i18next';
import { MemoryRouter, useLocation } from 'react-router-dom';
import '@/i18n';
import { WhatsNewContext } from '@/components/onboarding/whatsNewContext';
import { TourContext } from '@/components/tour/tourContext';
import type { TourDef } from '@/components/tour/tourRegistry';
import { DOCS_BASE_URL } from '@/config/docs';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { buildHelpMenuItems } from '../helpMenuItems';

const { availabilityMock, patchMock, startTour, openWhatsNew } = vi.hoisted(() => ({
  openWhatsNew: vi.fn(),
  startTour: vi.fn(),
  availabilityMock: vi.fn(),
  patchMock: vi.fn(),
}));

vi.mock('@/api/helpChat', async () => {
  const actual = await vi.importActual<typeof import('@/api/helpChat')>('@/api/helpChat');
  return { ...actual, fetchHelpChatAvailability: availabilityMock };
});

vi.mock('@/api/preferences', async () => {
  const actual = await vi.importActual<typeof import('@/api/preferences')>('@/api/preferences');
  return { ...actual, patchMyPreferences: patchMock };
});

const { preferenceKeys } = await import('@/api/preferences');
const { useAuthStore } = await import('@/store/authStore');
const { HelpMenu } = await import('../HelpMenu');
const { HelpChatLauncher } = await import('../HelpChatLauncher');
const { ShortcutProvider } = await import('@/shortcuts/ShortcutProvider');
const { ShortcutCheatSheet } = await import('@/shortcuts/ShortcutCheatSheet');
const { usePreferencesStore } = await import('@/store/preferencesStore');

const Path = () => <div data-testid="path">{useLocation().pathname}</div>;

function signIn(permissions: string[] | null) {
  useAuthStore.setState({
    user: permissions && {
      id: 'u-1',
      email: 'dana@example.com',
      display_name: 'Dana',
      role: 'Custom',
      role_id: null,
      permissions,
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: null,
    },
  });
}

function renderMenu(withLauncher = false, preferencesRead = false, path = '/queries', hasNews = false) {
  const news = hasNews ? [{ version: '2.11.0', items: [{ id: 'help_menu' }] }] : [];
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  if (preferencesRead) client.setQueryData(preferenceKeys.me(), { preferences: {} });
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <ShortcutProvider>
          <TourContext.Provider value={{ activeTourId: null, startTour, closeTour: vi.fn() }}>
            <WhatsNewContext.Provider
              value={{ unseen: news, releases: news, markSeen: vi.fn(), openWhatsNew }}
            >
              <HelpMenu />
            </WhatsNewContext.Provider>
          </TourContext.Provider>
          <ShortcutCheatSheet />
          {withLauncher && <HelpChatLauncher />}
          <Path />
        </ShortcutProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const button = () => screen.getByLabelText('Help and tours');

describe('HelpMenu', () => {
  beforeEach(() => {
    availabilityMock.mockReset();
    startTour.mockReset();
    openWhatsNew.mockReset();
    patchMock.mockReset().mockResolvedValue({ preferences: {} });
    signIn(null);
    usePreferencesStore.setState({ helpChatOpen: false });
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('links to the documentation in a new tab, and leaves the assistant out while it is off', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    expect(screen.queryByText('Documentation')).toBeNull();
    fireEvent.click(button());

    const link = (await screen.findByText('Documentation')).closest('a');
    expect(link).toHaveAttribute('href', DOCS_BASE_URL);
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    await waitFor(() => expect(button()).toHaveAttribute('aria-expanded', 'true'));
    expect(screen.queryByText('Ask the help assistant')).toBeNull();
  });

  it('keeps working when the availability cannot be read', async () => {
    availabilityMock.mockRejectedValue(new Error('down'));
    renderMenu();
    fireEvent.click(button());
    expect(await screen.findByText('Documentation')).toBeInTheDocument();
    expect(screen.queryByText('Ask the help assistant')).toBeNull();
  });

  it('opens the assistant when the organization has it on', async () => {
    availabilityMock.mockResolvedValue({ enabled: true });
    renderMenu();
    fireEvent.click(button());
    fireEvent.click(await screen.findByText('Ask the help assistant'));
    expect(usePreferencesStore.getState().helpChatOpen).toBe(true);
  });

  it('shares one availability request with the launcher', async () => {
    availabilityMock.mockResolvedValue({ enabled: true });
    renderMenu(true);
    expect(await screen.findByLabelText('Ask the help assistant')).toBeInTheDocument();
    expect(availabilityMock).toHaveBeenCalledTimes(1);
  });

  it('opens the shortcut cheat sheet', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    fireEvent.click(await screen.findByText('Keyboard shortcuts'));
    expect(await screen.findByText('Show this list')).toBeInTheDocument();
  });

  it('keeps the Enter that chose an entry from pressing what takes the focus next', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    const item = (await screen.findByText('Keyboard shortcuts')).closest('li')!;
    // `fireEvent` returns false when the default action was prevented.
    expect(fireEvent.keyDown(item, { key: 'Enter', keyCode: 13, which: 13 })).toBe(false);
    expect(await screen.findByText('Show this list')).toBeInTheDocument();
  });

  it('closes for the `?` it shows, and opens the cheat sheet', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    const item = (await screen.findByText('Documentation')).closest('li')!;
    fireEvent.keyDown(item, { key: 'a', keyCode: 65 });
    expect(button()).toHaveAttribute('aria-expanded', 'true');

    item.focus();
    fireEvent.keyDown(item, { key: '?', keyCode: 191, shiftKey: true });
    expect(await screen.findByText('Show this list')).toBeInTheDocument();
    expect(button()).toHaveAttribute('aria-expanded', 'false');
  });

  it('brings the welcome card back and opens the dashboard (#1470)', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    signIn(SYSTEM_ROLE_PERMISSIONS.ANALYST);
    renderMenu(false, true);
    fireEvent.click(button());
    fireEvent.click(await screen.findByText('Getting started'));
    expect(screen.getByTestId('path')).toHaveTextContent('/dashboard');
    await waitFor(() =>
      expect(patchMock).toHaveBeenCalledExactlyOnceWith({
        'onboarding.state': { welcome_dismissed: false },
      }),
    );
  });

  it.each([
    ['a role that only reviews, whose sidebar has no Dashboard entry', ['QUERY_REVIEW'], true, true],
    ['a user while the preferences are not read', SYSTEM_ROLE_PERMISSIONS.ANALYST, false, false],
    ['an auditor, who does not land on the dashboard', SYSTEM_ROLE_PERMISSIONS.AUDITOR, true, false],
    ['a user the card has nothing to say to', ['AUDIT_LOG_VIEW'], true, false],
  ])('offers the welcome card or not: %s', async (_who, permissions, read, offered) => {
    availabilityMock.mockResolvedValue({ enabled: false });
    signIn(permissions);
    renderMenu(false, read);
    fireEvent.click(button());
    await screen.findByText('Documentation');
    expect(screen.queryByText('Getting started') !== null).toBe(offered);
  });

  it.each([
    ['/queries', 'Dashboard'],
    ['/dashboard', 'Tour this page'],
  ])('starts the tour from %s, and names it %s', async (path, label) => {
    availabilityMock.mockResolvedValue({ enabled: false });
    signIn(SYSTEM_ROLE_PERMISSIONS.ANALYST);
    renderMenu(false, false, path);
    fireEvent.click(button());
    expect(await screen.findByText('Guided tours')).toBeInTheDocument();
    fireEvent.click(screen.getByText(label));
    // The button gets the focus back when the tour closes: the entry is gone by then.
    expect(startTour).toHaveBeenCalledExactlyOnceWith('dashboard', button());
    expect(screen.getByTestId('path')).toHaveTextContent(path);
  });

  it.each([
    ['an analyst', SYSTEM_ROLE_PERMISSIONS.ANALYST, ['Dashboard', 'Query editor'], ['Review queue']],
    ['a reviewer without the editor', ['QUERY_REVIEW'], ['Dashboard', 'Review queue'], ['Query editor']],
  ])('offers %s the tours of their own pages only', async (_who, permissions, offered, missing) => {
    availabilityMock.mockResolvedValue({ enabled: false });
    signIn(permissions);
    renderMenu();
    fireEvent.click(button());
    await screen.findByText('Guided tours');
    offered.forEach((name) => expect(screen.getByText(name)).toBeInTheDocument());
    missing.forEach((name) => expect(screen.queryByText(name)).toBeNull());
  });

  it("opens what's new from the menu, news or not (#1473)", async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    expect(button()).toHaveAttribute('title', 'Help and tours');
    expect(document.querySelector('.ant-badge-dot')).toBeNull();
    fireEvent.click(button());
    fireEvent.click(await screen.findByText("What's new"));
    expect(openWhatsNew).toHaveBeenCalledOnce();
  });

  it('shows a dot while there is news, and says so in its name (#1473)', () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu(false, false, '/queries', true);
    expect(document.querySelector('.ant-badge-dot')).not.toBeNull();
    const named = screen.getByRole('button', { name: 'Help and tours, something new to read' });
    expect(named).toHaveAttribute('title', 'Help and tours, something new to read');
  });

  it('offers no tour on a narrow screen', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    signIn(SYSTEM_ROLE_PERMISSIONS.ANALYST);
    vi.spyOn(window, 'matchMedia').mockImplementation(
      (query) =>
        ({
          matches: query === '(max-width: 720px)',
          addEventListener: () => undefined,
          removeEventListener: () => undefined,
        }) as unknown as MediaQueryList,
    );
    renderMenu();
    fireEvent.click(button());
    await screen.findByText('Documentation');
    expect(screen.queryByText('Guided tours')).toBeNull();
  });

  it('gives the focus back to its button when it closes', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    const item = (await screen.findByText('Documentation')).closest('li')!;
    item.focus();
    expect(item).toHaveFocus();
    fireEvent.keyDown(item, { key: 'Escape', keyCode: 27, which: 27 });
    expect(button()).toHaveFocus();
  });
});

describe('buildHelpMenuItems', () => {
  const t = ((key: string) => key) as unknown as TFunction;
  const tour = (id: TourDef['id']): TourDef => ({ id, route: `/${id}`, navId: id, steps: [] });
  const build = (
    assistantEnabled: boolean,
    welcomeAvailable = false,
    tours: TourDef[] = [],
    pathname = '/queries',
    characterShortcuts = true,
  ) =>
    buildHelpMenuItems({
      t,
      assistantEnabled,
      welcomeAvailable,
      showWelcome: vi.fn(),
      tours,
      pathname,
      startTour,
      openWhatsNew,
      characterShortcuts,
      openShortcuts: vi.fn(),
      openAssistant: vi.fn(),
    });

  it('offers the shortcut list on a phone only to turn single keys back on', () => {
    const entry = (on: boolean) =>
      build(false, false, [], '/queries', on).find((item) => item?.key === 'shortcuts');
    expect(entry(true)).toHaveProperty('className', 'hide-mobile');
    expect(entry(false)).toHaveProperty('className', undefined);
  });

  it('lists the entries in order', () => {
    expect(build(false).map((item) => item?.key)).toEqual(['whats-new', 'documentation', 'shortcuts']);
    expect(build(true).map((item) => item?.key)).toEqual([
      'whats-new',
      'documentation',
      'shortcuts',
      'assistant',
    ]);
    expect(build(true, true).map((item) => item?.key)).toEqual([
      'getting-started',
      'whats-new',
      'documentation',
      'shortcuts',
      'assistant',
    ]);
  });

  it('shows the ? only while single-key shortcuts are on', () => {
    const extra = (on: boolean) =>
      build(false, false, [], '/queries', on).find((item) => item?.key === 'shortcuts');
    expect(extra(true)).toHaveProperty('extra', expect.anything());
    expect(extra(false)).toHaveProperty('extra', false);
  });

  it('lists the tours after the welcome card, the one of this page first', () => {
    const items = build(false, true, [tour('dashboard'), tour('editor')], '/editor');
    expect(items.map((item) => item?.key ?? item?.type)).toEqual([
      'getting-started',
      'tours',
      'divider',
      'whats-new',
      'documentation',
      'shortcuts',
    ]);
    const { children } = items[1] as { children: { key: string; label: string }[] };
    expect(children.map(({ key, label }) => [key, label])).toEqual([
      ['tour-editor', 'help_menu.tour_this_page'],
      ['tour-dashboard', 'tour.dashboard.name'],
    ]);
  });

  it('opens the documentation unless the link itself was clicked', () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null);
    const documentation = build(false).find((item) => item?.key === 'documentation');
    const item = document.createElement('li');
    const link = item.appendChild(document.createElement('a'));
    const press = (type: string, target: Element) =>
      (documentation as { onClick: (info: unknown) => void }).onClick({ domEvent: { type, target } });

    press('click', link);
    expect(open).not.toHaveBeenCalled();
    press('keydown', item);
    expect(open).toHaveBeenCalledExactlyOnceWith(DOCS_BASE_URL, '_blank', 'noopener,noreferrer');
    press('click', item);
    expect(open).toHaveBeenCalledTimes(2);
    open.mockRestore();
  });
});

describe('the name of the button with news', () => {
  const locales = import.meta.glob<{ help_menu: { open: string; open_with_news: string } }>(
    '/src/locales/*.json',
    { eager: true, import: 'default' },
  );

  it.each(Object.entries(locales))('contains its usual name in %s', (_file, { help_menu: menu }) => {
    expect(menu.open_with_news).toContain(menu.open);
  });
});
