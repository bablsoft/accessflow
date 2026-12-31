import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App, ConfigProvider } from 'antd';
import {
  createMemoryRouter,
  MemoryRouter,
  Outlet,
  Route,
  RouterProvider,
  Routes,
  useBlocker,
  useNavigate,
} from 'react-router-dom';
import '@/i18n';
import type { OnboardingState } from '@/types/api';
import { tourAnchor } from '../tourAnchor';
import { useTour, useTourOpen } from '../useTour';

const { onboarding, markTourSeen } = vi.hoisted(() => ({
  onboarding: { current: {} as unknown },
  markTourSeen: vi.fn(),
}));

vi.mock('@/hooks/useOnboardingState', () => ({
  useOnboardingState: () => ({ state: onboarding.current, ready: true, markTourSeen }),
}));

const { TourProvider } = await import('../TourProvider');

const ALL = [
  'dashboard-tiles',
  'dashboard-widgets',
  'dashboard-customize',
  'nav-sidebar',
  'topbar-search',
  'topbar-notifications',
  'topbar-help',
];

const TILES = 'Your numbers at a glance';
const SIDEBAR = 'Find your way around';
const HELP = 'Help is always here';
const UNAVAILABLE = /There is nothing to show on this page right now/;

const EDITOR_SQL = 'Write your query';
const LIST = 'Your queue';

function Shell({ anchors, children }: { anchors: string[]; children?: React.ReactNode }) {
  const { activeTourId, startTour, closeTour } = useTour();
  const tourOpen = useTourOpen();
  const navigate = useNavigate();
  return (
    <>
      <output data-testid="active">{activeTourId ?? 'none'}</output>
      <output data-testid="open">{String(tourOpen)}</output>
      <button type="button" onClick={() => startTour('dashboard')}>start</button>
      <button type="button" onClick={() => startTour('editor')}>start the editor tour</button>
      <button type="button" onClick={() => startTour('reviews')}>start the review tour</button>
      <button
        type="button"
        onClick={() => startTour('dashboard', document.getElementById('elsewhere'))}
      >
        start from the card
      </button>
      <button type="button" onClick={closeTour}>close it</button>
      <button type="button" onClick={() => navigate('/queries')}>to the queries</button>
      <button type="button" onClick={() => navigate('/dashboard')}>to the dashboard</button>
      <section id="elsewhere" tabIndex={-1} />
      {anchors.map((anchor) => (
        <div key={anchor} {...tourAnchor(anchor)} />
      ))}
      {children}
    </>
  );
}

function renderShell(anchors: string[] = ALL, url = '/dashboard') {
  const ui = (list: string[]) => (
    // Ant Design's popup motion never ends in jsdom.
    <ConfigProvider theme={{ token: { motion: false } }}>
      <App>
        <MemoryRouter initialEntries={[url]}>
          <TourProvider>
            <Routes>
              <Route path="/dashboard" element={<Shell anchors={list} />} />
              <Route path="*" element={<Shell anchors={[]} />} />
            </Routes>
          </TourProvider>
        </MemoryRouter>
      </App>
    </ConfigProvider>
  );
  const view = render(ui(anchors));
  return { ...view, setAnchors: (list: string[]) => view.rerender(ui(list)) };
}

const click = (name: string) => fireEvent.click(screen.getByText(name));
const overlay = () => document.querySelector('.ant-tour, .ant-tour-mask');
const wait = (ms: number) => act(() => new Promise((resolve) => setTimeout(resolve, ms)));

async function open(anchors?: string[], title = TILES) {
  const view = renderShell(anchors);
  screen.getByText('start').focus();
  click('start');
  await screen.findByText(title);
  return view;
}

function matchNarrow(initial: boolean) {
  let narrow = initial;
  const listeners = new Set<() => void>();
  vi.spyOn(window, 'matchMedia').mockImplementation(
    (query) =>
      ({
        matches: narrow && query === '(max-width: 720px)',
        media: query,
        addEventListener: (_type: string, listener: () => void) => listeners.add(listener),
        removeEventListener: (_type: string, listener: () => void) => listeners.delete(listener),
      }) as unknown as MediaQueryList,
  );
  return {
    change: (next: boolean) => {
      narrow = next;
      act(() => listeners.forEach((listener) => listener()));
    },
  };
}

describe('TourProvider', () => {
  beforeEach(() => {
    onboarding.current = { steps: [], tours_seen: [] };
    markTourSeen.mockReset();
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockReturnValue({
      left: 10, top: 10, right: 110, bottom: 60, width: 100, height: 50, x: 10, y: 10,
    } as DOMRect);
    Element.prototype.scrollIntoView = vi.fn();
  });

  afterEach(() => {
    vi.restoreAllMocks();
    delete (Element.prototype as Partial<Element>).scrollIntoView;
  });

  describe('opens for a click only', () => {
    it.each<[string, string, OnboardingState]>([
      ['a first visit', '/dashboard', {}],
      ['a user who saw it', '/dashboard', { tours_seen: ['dashboard'] }],
      ['the welcome card brought back', '/dashboard', { welcome_dismissed: false }],
      ['a URL that asks for it', '/dashboard?tour=dashboard', {}],
      ['a URL with a hash', '/dashboard#tour', {}],
    ])('not for %s', async (_case, url, state) => {
      onboarding.current = state;
      renderShell(ALL, url);
      await wait(50);
      expect(overlay()).toBeNull();
      expect(screen.getByTestId('active')).toHaveTextContent('none');
    });

    it('for startTour', async () => {
      await open();
      expect(overlay()).not.toBeNull();
      expect(screen.getByTestId('active')).toHaveTextContent('dashboard');
      expect(screen.getByText('Step 1 of 7')).toBeInTheDocument();
    });
  });

  it('leaves out a step whose anchor is missing, and numbers the rest without a gap', async () => {
    await open(['nav-sidebar', 'topbar-search', 'topbar-help'].concat('dashboard-tiles'));
    expect(screen.getByText('Step 1 of 4')).toBeInTheDocument();
    click('Next');
    expect(await screen.findByText(SIDEBAR)).toBeInTheDocument();
    expect(screen.getByText('Step 2 of 4')).toBeInTheDocument();
    click('Previous');
    expect(await screen.findByText(TILES)).toBeInTheDocument();
    expect(screen.queryByText('Previous')).toBeNull();
  });

  it('waits for the first anchor', async () => {
    const { setAnchors } = renderShell(['nav-sidebar', 'topbar-help']);
    click('start');
    await wait(60);
    expect(overlay()).toBeNull();
    setAnchors(ALL);
    expect(await screen.findByText(TILES)).toBeInTheDocument();
  });

  it('starts without the first anchor when that does not come', async () => {
    let now = 0;
    vi.spyOn(performance, 'now').mockImplementation(() => (now += 1000));
    renderShell(['nav-sidebar', 'topbar-help']);
    click('start');
    expect(await screen.findByText(SIDEBAR)).toBeInTheDocument();
    expect(screen.getByText('Step 1 of 2')).toBeInTheDocument();
  });

  it('says so, and opens nothing, with fewer than two anchors', async () => {
    renderShell(['dashboard-tiles']);
    click('start');
    expect(await screen.findByText(UNAVAILABLE)).toBeInTheDocument();
    expect(overlay()).toBeNull();
    expect(markTourSeen).not.toHaveBeenCalled();
  });

  it('tells the page whether a tour is open', async () => {
    await open();
    expect(screen.getByTestId('open')).toHaveTextContent('true');
    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.getByTestId('open')).toHaveTextContent('false');
  });

  describe('waits for what the tour names, not for its first step', () => {
    const renderPage = (url: string, children: React.ReactNode) => {
      const ui = (content: React.ReactNode) => (
        <ConfigProvider theme={{ token: { motion: false } }}>
          <App>
            <MemoryRouter initialEntries={[url]}>
              <TourProvider>
                <Shell anchors={[]}>{content}</Shell>
              </TourProvider>
            </MemoryRouter>
          </App>
        </ConfigProvider>
      );
      const view = render(ui(children));
      return { setPage: (content: React.ReactNode) => view.rerender(ui(content)) };
    };

    it('the editor without its schema column, which a narrow window hides', async () => {
      // The clock stands still, so a start that waited for the column would never end.
      vi.spyOn(performance, 'now').mockReturnValue(0);
      renderPage(
        '/editor',
        <>
          <div {...tourAnchor('editor-sql')} />
          <div {...tourAnchor('editor-submit')} />
        </>,
      );
      click('start the editor tour');
      expect(await screen.findByText(EDITOR_SQL)).toBeInTheDocument();
    });

    it('the review queue until it is loaded, so that the preview is not left out', async () => {
      const { setPage } = renderPage(
        '/reviews',
        <>
          <div {...tourAnchor('reviews-tabs')} />
          <div {...tourAnchor('reviews-list')}>
            <div className="ant-skeleton" />
          </div>
        </>,
      );
      click('start the review tour');
      await wait(60);
      expect(overlay()).toBeNull();
      setPage(
        <>
          <div {...tourAnchor('reviews-tabs')} />
          <div {...tourAnchor('reviews-list')} />
          <div {...tourAnchor('reviews-preview')} />
        </>,
      );
      expect(await screen.findByText('Step 1 of 3')).toBeInTheDocument();
      click('Next');
      expect(await screen.findByText(LIST)).toBeInTheDocument();
    });
  });

  it('does not start on a narrow screen', async () => {
    matchNarrow(true);
    renderShell();
    click('start');
    await wait(50);
    expect(overlay()).toBeNull();
  });

  describe('is seen once the user closes it', () => {
    it.each<[string, () => void]>([
      ['the close button', () => fireEvent.click(document.querySelector('.ant-tour-close')!)],
      ['Escape', () => fireEvent.keyDown(window, { key: 'Escape' })],
    ])('with %s', async (_how, close) => {
      await open();
      close();
      await waitFor(() => expect(overlay()).toBeNull());
      expect(markTourSeen).toHaveBeenCalledExactlyOnceWith('dashboard');
      expect(screen.getByText('start')).toHaveFocus();
    });

    // Ant Design calls `onClose` for its Finish button too, which is what this relies on.
    it('with Finish, at the end, and can be replayed from the first step', async () => {
      await open(['dashboard-tiles', 'topbar-help']);
      click('Next');
      await screen.findByText(HELP);
      expect(screen.queryByText('Next')).toBeNull();
      click('Finish');
      await waitFor(() => expect(overlay()).toBeNull());
      expect(markTourSeen).toHaveBeenCalledExactlyOnceWith('dashboard');

      click('start');
      expect(await screen.findByText(TILES)).toBeInTheDocument();
    });
  });

  it('gives the focus to the element it was asked to', async () => {
    renderShell();
    click('start from the card');
    await screen.findByText(TILES);
    fireEvent.keyDown(window, { key: 'Escape' });
    expect(document.getElementById('elsewhere')).toHaveFocus();
  });

  it('gives the focus to the page when what started the tour is on another one', async () => {
    renderShell();
    const main = document.createElement('main');
    main.id = 'main-content';
    main.tabIndex = -1;
    const step = document.createElement('button');
    document.body.append(main, step);
    try {
      step.focus();
      click('start');
      await screen.findByText(TILES);
      step.remove();
      fireEvent.keyDown(window, { key: 'Escape' });
      expect(main).toHaveFocus();
    } finally {
      main.remove();
    }
  });

  describe('closes without counting as seen', () => {
    it('when the user leaves the page, and stays closed when they return', async () => {
      await open();
      click('to the queries');
      expect(overlay()).toBeNull();
      click('to the dashboard');
      await wait(50);
      expect(overlay()).toBeNull();
      expect(markTourSeen).not.toHaveBeenCalled();
    });

    it('when something else needs the screen', async () => {
      await open();
      await waitFor(() => expect(screen.getByText('start')).not.toHaveFocus());
      click('close it');
      await waitFor(() => expect(overlay()).toBeNull());
      expect(markTourSeen).not.toHaveBeenCalled();
      expect(screen.getByText('start')).toHaveFocus();
    });

    it('when the window becomes narrow, and gives the focus back', async () => {
      const narrow = matchNarrow(false);
      await open();
      await waitFor(() => expect(screen.getByText('start')).not.toHaveFocus());
      narrow.change(true);
      expect(overlay()).toBeNull();
      expect(markTourSeen).not.toHaveBeenCalled();
      expect(screen.getByText('start')).toHaveFocus();
    });
  });

  it('opens the page of the tour first', async () => {
    renderShell(ALL, '/queries');
    click('start');
    expect(await screen.findByText(TILES)).toBeInTheDocument();
  });

  it('gives up waiting when the user goes on to another page', async () => {
    const { setAnchors } = renderShell([]);
    click('start');
    await wait(40);
    click('to the queries');
    await wait(40);
    setAnchors(ALL);
    click('to the dashboard');
    await wait(60);
    expect(overlay()).toBeNull();
    expect(screen.queryByText(UNAVAILABLE)).toBeNull();
  });

  it('gives up waiting when it is closed or unmounted meanwhile', async () => {
    const { setAnchors, unmount } = renderShell([]);
    click('start');
    click('close it');
    setAnchors(ALL);
    await wait(60);
    expect(overlay()).toBeNull();

    setAnchors([]);
    click('start');
    await wait(40);
    unmount();
    const frame = vi.spyOn(window, 'requestAnimationFrame');
    await wait(60);
    expect(frame).not.toHaveBeenCalled();
  });

  it('moves the focus into the panel, and back when its button disappears', async () => {
    await open();
    const next = () => screen.getByText('Next').closest('button');
    await waitFor(() => expect(next()).toHaveFocus());
    expect(next()).toHaveAccessibleDescription(/^These tiles count .* Step 1 of 7$/);
    expect(screen.getByRole('dialog')).toHaveAccessibleName(TILES);
    expect(screen.getByRole('dialog')).toHaveAttribute('aria-modal', 'true');
    // The next step is read out, though the focus stays on the button.
    [TILES, /^These tiles count/, 'Step 1 of 7'].forEach((text) =>
      expect(screen.getByText(text)).toHaveAttribute('aria-live', 'polite'),
    );

    fireEvent.keyDown(window, { key: 'ArrowRight' });
    await screen.findByText('Step 2 of 7');
    expect(next()).toHaveFocus();
    const previous = screen.getByText('Previous').closest('button')!;
    previous.focus();
    fireEvent.click(previous);
    await screen.findByText('Step 1 of 7');
    await waitFor(() => expect(next()).toHaveFocus());
  });

  it('scrolls to each target at once, also when the window already shows it', async () => {
    const scroll = vi.mocked(Element.prototype.scrollIntoView);
    await open(['dashboard-tiles', 'topbar-help']);
    const target = (anchor: string) => document.querySelector(`[data-tour="${anchor}"]`);
    expect(scroll.mock.contexts).toContain(target('dashboard-tiles'));
    expect(scroll.mock.contexts).not.toContain(target('topbar-help'));
    click('Next');
    await screen.findByText(HELP);
    expect(scroll.mock.contexts).toContain(target('topbar-help'));
    scroll.mock.calls.forEach(([options]) =>
      expect(options).toEqual({ block: 'start', behavior: 'instant' }),
    );
  });

  it('keeps a click off the target', async () => {
    await open();
    expect(document.querySelector('.ant-tour-mask')).toHaveStyle({ pointerEvents: 'auto' });
  });

  describe('from a page that asks before it is left', () => {
    const now = vi.fn<() => number>();

    function Guarded() {
      const blocker = useBlocker(({ nextLocation }) => nextLocation.pathname === '/dashboard');
      return (
        <>
          <Shell anchors={[]} />
          <button type="button" onClick={() => blocker.proceed?.()}>discard</button>
          <button type="button" onClick={() => blocker.reset?.()}>stay</button>
        </>
      );
    }

    function renderGuarded() {
      const router = createMemoryRouter(
        [
          {
            element: (
              <ConfigProvider theme={{ token: { motion: false } }}>
                <App>
                  <TourProvider>
                    <Outlet />
                  </TourProvider>
                </App>
              </ConfigProvider>
            ),
            children: [
              { path: '/dashboard', element: <Shell anchors={ALL} /> },
              { path: '/form', element: <Guarded /> },
            ],
          },
        ],
        { initialEntries: ['/form'] },
      );
      render(<RouterProvider router={router} />);
      return router;
    }

    beforeEach(() => {
      now.mockReturnValue(0);
      vi.spyOn(performance, 'now').mockImplementation(now);
    });

    it('starts once the user lets go, however long that took', async () => {
      renderGuarded();
      click('start');
      await wait(40);
      expect(overlay()).toBeNull();
      now.mockReturnValue(60_000);
      click('discard');
      expect(await screen.findByText(TILES)).toBeInTheDocument();
    });

    it('does not start on a later visit when the user stays', async () => {
      renderGuarded();
      click('start');
      click('stay');
      click('to the dashboard');
      click('discard');
      await waitFor(() => expect(document.querySelector('[data-tour]')).not.toBeNull());
      await wait(60);
      expect(overlay()).toBeNull();
    });

    it('does not start when it was called off meanwhile', async () => {
      renderGuarded();
      click('start');
      click('close it');
      click('discard');
      await waitFor(() => expect(document.querySelector('[data-tour]')).not.toBeNull());
      await wait(60);
      expect(overlay()).toBeNull();
    });

    it('does not take an earlier start in the history for this one', async () => {
      const router = renderGuarded();
      click('start');
      click('discard');
      await screen.findByText(TILES);
      fireEvent.keyDown(window, { key: 'Escape' });
      await act(() => router.navigate('/form'));
      now.mockReturnValue(1000);
      click('start');
      click('stay');
      await act(() => router.navigate(-1));
      click('discard');
      await waitFor(() => expect(document.querySelector('[data-tour]')).not.toBeNull());
      await wait(60);
      expect(overlay()).toBeNull();
    });

    it('does not start again when the browser goes back to it', async () => {
      const router = renderGuarded();
      click('start');
      click('discard');
      await screen.findByText(TILES);
      fireEvent.keyDown(window, { key: 'Escape' });
      await act(() => router.navigate('/dashboard?period=7d'));
      await act(() => router.navigate(-1));
      await wait(60);
      expect(overlay()).toBeNull();
    });
  });

  it('measures its target again when the page moves or grows', async () => {
    const observed: Element[] = [];
    let grow = () => undefined as void;
    vi.stubGlobal(
      'ResizeObserver',
      class {
        constructor(callback: () => void) {
          grow = callback;
        }
        observe(element: Element) {
          observed.push(element);
        }
        unobserve() {}
        disconnect() {}
      },
    );
    try {
      await open();
      const tiles = document.querySelector('[data-tour="dashboard-tiles"]')!;
      expect(observed).toEqual(expect.arrayContaining([tiles, tiles.parentElement]));
      const onResize = vi.fn();
      window.addEventListener('resize', onResize);
      act(() => grow());
      const afterGrowth = onResize.mock.calls.length;
      fireEvent.scroll(tiles.parentElement!);
      expect(onResize.mock.calls.length).toBeGreaterThan(afterGrowth);
      onResize.mockClear();
      fireEvent.scroll(document);
      expect(onResize).not.toHaveBeenCalled();
      window.removeEventListener('resize', onResize);
    } finally {
      vi.unstubAllGlobals();
    }
  });
});
