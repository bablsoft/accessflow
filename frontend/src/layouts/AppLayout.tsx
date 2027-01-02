import { useEffect, useMemo, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { buildNavGroups, Sidebar } from '@/components/common/Sidebar';
import { activeNavEntry, flattenNav, visibleNavGroups } from '@/components/common/navModel';
import { CommandPaletteContext } from '@/components/command/CommandPaletteContext';
import { CommandPalette } from '@/components/command/CommandPalette';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { useEnterAnimation } from '@/motion/useEnterAnimation';
import { SetupProgressWidget } from '@/components/common/SetupProgressWidget';
import { Topbar } from '@/components/common/Topbar';
import { HelpChatLauncher } from '@/components/help/HelpChatLauncher';
import { WhatsNewProvider } from '@/components/onboarding/WhatsNewProvider';
import { TourProvider } from '@/components/tour/TourProvider';
import { useTour } from '@/components/tour/useTour';
import { RealtimeBridge } from '@/realtime/RealtimeBridge';
import { ErrorBoundary } from '@/components/layout/ErrorBoundary';
import { useAuthStore } from '@/store/authStore';
import { usePreferencesStore } from '@/store/preferencesStore';
import { usePendingReviewCounts } from '@/hooks/usePendingReviewCounts';
import { usePreferencesSync } from '@/hooks/usePreferencesSync';
import { SHORTCUT_DEFINITIONS, type ShortcutId } from '@/shortcuts/definitions';
import { ShortcutCheatSheet } from '@/shortcuts/ShortcutCheatSheet';
import { ShortcutProvider } from '@/shortcuts/ShortcutProvider';
import { useShortcut, useShortcutSheet } from '@/shortcuts/useShortcut';
import '@/components/common/common.css';
import { useSwitchedOffSurfaceWork } from '@/hooks/useSwitchedOffSurfaceWork';
import { RouteAnnouncer } from './RouteAnnouncer';
import './app-layout.css';

/** One `g …` shortcut, in use while its destination is in the user's menu. */
function NavShortcut({ id, to }: { id: ShortcutId; to: string }) {
  const navigate = useNavigate();
  useShortcut(id, () => void navigate(to));
  return null;
}

export function AppLayout() {
  return (
    <ShortcutProvider>
      <TourProvider>
        <WhatsNewProvider>
          <AppShell />
        </WhatsNewProvider>
      </TourProvider>
    </ShortcutProvider>
  );
}

function AppShell() {
  const user = useAuthStore((s) => s.user);
  const sidebarCollapsed = usePreferencesStore((s) => s.sidebarCollapsed);
  const toggleSidebar = usePreferencesStore((s) => s.toggleSidebar);
  const [mobileOpen, setMobileOpen] = useState(false);
  const location = useLocation();
  const { t } = useTranslation();
  usePreferencesSync();

  // One badge for the unified review queue (#772): the sum over every queue the user may work.
  const { total: pendingCount } = usePendingReviewCounts();

  const [paletteOpen, setPaletteOpen] = useState(false);
  const sheet = useShortcutSheet();
  const recordNavVisit = usePreferencesStore((s) => s.recordNavVisit);
  // Between the phone drawer (≤720px) and a full desktop, the sidebar is an icon rail.
  const narrow = useMediaQuery('(min-width: 721px) and (max-width: 1024px)');
  const pageRef = useRef<HTMLElement>(null);
  useEnterAnimation(pageRef, location.pathname);

  useEffect(() => {
    setMobileOpen(false);
  }, [location.pathname]);

  const switchedOffWork = useSwitchedOffSurfaceWork(user);
  const navEntries = useMemo(
    () => (user ? flattenNav(visibleNavGroups(buildNavGroups(t), user, switchedOffWork)) : []),
    [t, user, switchedOffWork],
  );
  const activeNavId = activeNavEntry(navEntries, location.pathname)?.item.id ?? null;

  useEffect(() => {
    if (activeNavId) recordNavVisit(activeNavId);
  }, [activeNavId, recordNavVisit]);

  const { activeTourId, closeTour } = useTour();
  const setPalette = (next: boolean) => {
    // One overlay at a time: ⌘K also works while the cheat sheet is open.
    if (next) {
      sheet.setOpen(false);
      // It would open behind the mask of a tour. Closed first, so that the tour has given the focus
      // back before the palette takes it.
      flushSync(closeTour);
    }
    setPaletteOpen(next);
  };
  const openPalette = () => setPalette(true);
  // Shortcuts rest while a tour is open, but the sheet can open while one waits for its page.
  useEffect(() => {
    if (sheet.open) closeTour();
  }, [sheet.open, closeTour]);
  // Its panel is outside the shell, so it would cover the targets and still take the focus.
  const setHelpChatOpen = usePreferencesStore((s) => s.setHelpChatOpen);
  useEffect(() => {
    if (activeTourId) setHelpChatOpen(false);
  }, [activeTourId, setHelpChatOpen]);

  useShortcut('palette.open', () => setPalette(!paletteOpen), { enabled: user !== null });
  useShortcut('palette.open_slash', openPalette, { enabled: user !== null });

  if (!user) return null;

  return (
    // The mask of a tour stops the mouse only.
    <div className="af-app-shell" inert={activeTourId !== null}>
      <a className="af-skip-link" href="#main-content">
        {t('common.skip_to_content')}
      </a>
      <RealtimeBridge />
      <Sidebar
        user={user}
        pendingCount={pendingCount}
        collapsed={sidebarCollapsed || narrow}
        onToggle={toggleSidebar}
        mobileOpen={mobileOpen}
        onMobileClose={() => setMobileOpen(false)}
      />
      <div className="af-app-main">
        <Topbar
          onOpenMobileNav={() => setMobileOpen(true)}
          onOpenCommandPalette={openPalette}
        />
        <div className="af-app-content">
          <SetupProgressWidget />
          <main ref={pageRef} id="main-content" tabIndex={-1} className="af-app-content-page">
            <ErrorBoundary resetKey={location.pathname}>
              <CommandPaletteContext value={openPalette}>
                <Outlet />
              </CommandPaletteContext>
            </ErrorBoundary>
          </main>
          <RouteAnnouncer target={pageRef} />
        </div>
      </div>
      {/* Authenticated-only by construction: AppLayout never renders on /login or /setup. */}
      <HelpChatLauncher />
      <CommandPalette open={paletteOpen} onClose={() => setPaletteOpen(false)} user={user} />
      {SHORTCUT_DEFINITIONS.map(({ id, navId }) => {
        const entry = navId && navEntries.find((e) => e.item.id === navId);
        return entry ? <NavShortcut key={id} id={id} to={entry.item.to} /> : null;
      })}
      <ShortcutCheatSheet />
    </div>
  );
}
