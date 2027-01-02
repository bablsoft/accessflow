import { useEffect, useRef, type RefObject } from 'react';
import { useLocation, useNavigationType } from 'react-router-dom';
import { currentPageTitle, useCurrentPageTitle } from '@/hooks/useDocumentTitle';

/**
 * Tells a keyboard or screen-reader user that the page changed: moves the focus to `target`, so the
 * next Tab lands in the page, and reads the page's title. A browser does both for a page load, so
 * neither happens for the first page, nor for a redirect on the way to it. Mounted after the page,
 * because its effects must run after those that name the page.
 */
export function RouteAnnouncer({ target }: { target: RefObject<HTMLElement | null> }) {
  const { pathname } = useLocation();
  const navigationType = useNavigationType();
  const title = useCurrentPageTitle();
  const region = useRef<HTMLDivElement>(null);
  const lastPath = useRef(pathname);
  const navigated = useRef(false);

  useEffect(() => {
    if (lastPath.current === pathname) return;
    lastPath.current = pathname;
    if (!navigated.current && navigationType === 'REPLACE') return;
    navigated.current = true;
    const main = target.current;
    // A field the new page focused itself keeps the focus.
    if (main && !main.contains(document.activeElement)) main.focus({ preventScroll: true });
  }, [pathname, navigationType, target]);

  useEffect(() => {
    if (!navigated.current) return;
    // `title` is from before the new page named itself. A new node, so the same title is read again.
    region.current?.replaceChildren(currentPageTitle() ?? '');
  }, [pathname, title]);

  return <div ref={region} className="u-sr-only" aria-live="polite" data-testid="route-announcer" />;
}
