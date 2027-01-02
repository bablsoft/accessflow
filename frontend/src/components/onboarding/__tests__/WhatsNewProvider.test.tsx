import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import '@/i18n';
import type { WhatsNewRelease } from '@/config/whatsNew';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';

const { build, news, markSeen, closeTour } = vi.hoisted(() => ({
  build: { version: '2.11.3' },
  news: { releases: [] as unknown[], ready: true },
  markSeen: vi.fn(),
  closeTour: vi.fn(),
}));

vi.mock('@/config/version', () => ({
  get APP_VERSION() {
    return build.version;
  },
}));
vi.mock('@/hooks/useWhatsNew', () => ({
  useWhatsNew: () => ({ unseen: news.releases, releases: news.releases, ready: news.ready, markSeen }),
}));
vi.mock('@/components/tour/useTour', () => ({ useTour: () => ({ closeTour }) }));

const { WhatsNewProvider } = await import('../WhatsNewProvider');
const { useWhatsNewPanel } = await import('../whatsNewContext');

const RELEASE: WhatsNewRelease = {
  version: '2.11.0',
  items: [{ id: 'guided_tours', navId: 'dashboard' }, { id: 'help_menu' }],
};

function Shell({ keepOpener }: { keepOpener: boolean }) {
  const { unseen, openWhatsNew } = useWhatsNewPanel();
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const [opened, setOpened] = useState(false);
  return (
    <main id="main-content" tabIndex={-1}>
      <div data-testid="path">{pathname}</div>
      <div data-testid="unseen">{unseen.length}</div>
      {(keepOpener || !opened) && (
        <button
          type="button"
          onClick={() => {
            setOpened(true);
            openWhatsNew();
          }}
        >
          open the panel
        </button>
      )}
      <button type="button" onClick={() => navigate('/reviews')}>
        leave
      </button>
      <button type="button" onClick={() => navigate(-1)}>
        back
      </button>
    </main>
  );
}

function renderProvider(releases: WhatsNewRelease[] = [RELEASE], keepOpener = true) {
  news.releases = releases;
  const tree = () => (
    <MemoryRouter initialEntries={['/queries']}>
      <WhatsNewProvider>
        <Shell keepOpener={keepOpener} />
      </WhatsNewProvider>
    </MemoryRouter>
  );
  const { rerender } = render(tree());
  return () => rerender(tree());
}

const panel = () => screen.queryByRole('dialog');
const press = (name: string) => fireEvent.click(screen.getByText(name));
const closed = () => waitFor(() => expect(panel()).toBeNull());

describe('WhatsNewProvider', () => {
  beforeEach(() => {
    build.version = '2.11.3';
    news.ready = true;
    markSeen.mockReset();
    closeTour.mockReset();
    useAuthStore.setState({
      user: {
        id: 'u-1',
        email: 'dana@example.com',
        display_name: 'Dana',
        role: 'ANALYST',
        role_id: null,
        permissions: SYSTEM_ROLE_PERMISSIONS.ANALYST,
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: null,
      },
    });
  });

  it('shares the news, and opens nothing by itself', () => {
    renderProvider();
    expect(screen.getByTestId('unseen')).toHaveTextContent('1');
    expect(panel()).toBeNull();
    expect(markSeen).not.toHaveBeenCalled();
  });

  it('lists the releases, and marks them seen when it opens', () => {
    renderProvider();
    press('open the panel');
    const dialog = within(panel()!);
    expect(dialog.getByRole('heading', { level: 2 })).toHaveTextContent("What's new in 2.11.0");
    expect(dialog.getAllByRole('listitem')).toHaveLength(2);
    // A patch is a line in the section of its minor release.
    const link = dialog.getByRole('link', { name: 'Full changelog on the website' });
    expect(link).toHaveAttribute('href', 'https://accessflow.io/changelog/#v2-11-0');
    expect(link).toHaveAttribute('target', '_blank');
    expect(markSeen).toHaveBeenCalledOnce();
    // One that still waits for its page would open over the panel.
    expect(closeTour).toHaveBeenCalledOnce();
  });

  it('counts as seen when it was opened before the preferences were read', () => {
    news.ready = false;
    const update = renderProvider([]);
    press('open the panel');
    // Nobody knows yet whether there is news.
    expect(within(panel()!).queryByText('There is nothing new to show for this version.')).toBeNull();
    markSeen.mockReset();

    news.ready = true;
    news.releases = [RELEASE];
    update();
    expect(within(panel()!).getAllByRole('listitem')).toHaveLength(2);
    expect(markSeen).toHaveBeenCalledOnce();
    update();
    expect(markSeen).toHaveBeenCalledOnce();
  });

  it('opens the page of an item, and has no button for an item without one', async () => {
    renderProvider();
    press('open the panel');
    expect(within(panel()!).getAllByRole('button', { name: /^Open / })).toHaveLength(1);
    press('Open Dashboard');
    expect(screen.getByTestId('path')).toHaveTextContent('/dashboard');
    await closed();
  });

  it.each([
    ['gives the focus back to the button that opened it', 'Close', true],
    ['leaves the focus to the page it opens', 'Open Dashboard', false],
  ])('%s', async (_name, button, returned) => {
    renderProvider();
    const opener = screen.getByText('open the panel');
    opener.focus();
    press('open the panel');
    fireEvent.click(within(panel()!).getByRole('button', { name: button }));
    // As `RouteAnnouncer` does when the page changes.
    if (!returned) document.getElementById('main-content')!.focus();
    await closed();
    await waitFor(() => expect(returned ? opener : document.getElementById('main-content')).toHaveFocus());
  });

  it('says so when there is nothing to list, and still links to the changelog', () => {
    build.version = 'dev';
    renderProvider([]);
    press('open the panel');
    const dialog = within(panel()!);
    expect(dialog.getByText('There is nothing new to show for this version.')).toBeInTheDocument();
    expect(dialog.getByRole('link')).toHaveAttribute('href', 'https://accessflow.io/changelog/');
  });

  it('closes when the page changes, and does not come back with it', async () => {
    renderProvider();
    press('open the panel');
    press('leave');
    await closed();
    press('back');
    expect(screen.getByTestId('path')).toHaveTextContent('/queries');
    expect(panel()).toBeNull();
  });

  it('leaves the focus on the page when the button that opened it is gone', async () => {
    renderProvider([RELEASE], false);
    screen.getByText('open the panel').focus();
    press('open the panel');
    expect(screen.queryByText('open the panel')).toBeNull();
    fireEvent.click(within(panel()!).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(document.getElementById('main-content')).toHaveFocus());
  });
});
