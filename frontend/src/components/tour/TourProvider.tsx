import {
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { App as AntdApp, Tour, type TourStepProps } from 'antd';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import { useOnboardingState } from '@/hooks/useOnboardingState';
import type { TourId } from '@/types/api';
import { TourContext } from './tourContext';
import { findAnchor, pageReady, resolveSteps, TOURS, type TourDef, type TourStepDef } from './tourRegistry';
import { TOO_NARROW_FOR_TOURS } from './useTour';

/** A page is loaded on demand and may fetch before it shows what the tour is about. */
const WAIT_MS = 3000;
const MIN_STEPS = 2;

const NEXT_BUTTON = 'af-tour-next';

// Never `smooth`: the target is measured right after the jump, before the page has moved.
const SCROLL: ScrollIntoViewOptions = { block: 'start', behavior: 'instant' };

interface TourRequest {
  id: TourId;
  def: TourDef;
  returnFocusTo: HTMLElement | null;
}

interface ActiveTour extends TourRequest {
  steps: TourStepDef[];
}

/**
 * The text of a step. Ant Design neither calls its panel a dialog nor moves the focus into it, so
 * both are done here: the focus when the tour opens, and when the button that had it is gone.
 */
function StepText({ id, titleId, step, children }: {
  id: string;
  titleId: string;
  step: number;
  children: ReactNode;
}) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    // A new panel is attached to the document only after this effect.
    const frame = requestAnimationFrame(() => {
      const panel = ref.current?.closest('.ant-tour');
      if (!panel) return;
      panel.setAttribute('role', 'dialog');
      panel.setAttribute('aria-modal', 'true');
      panel.setAttribute('aria-labelledby', titleId);
      if (panel.contains(document.activeElement)) return;
      panel.querySelector<HTMLElement>(`.${NEXT_BUTTON}`)?.focus({ preventScroll: true });
    });
    return () => cancelAnimationFrame(frame);
  }, [step, titleId]);
  return (
    <div ref={ref} id={id} aria-live="polite">
      {children}
    </div>
  );
}

/**
 * Keeps the target in sight and the highlight on it. Ant Design scrolls to a target only when it is
 * outside the window, and measures it when the window scrolls or changes size. Here the page scrolls
 * inside the shell, so a target can be inside the window and still be hidden by the page header; and
 * the page can grow above it, because the welcome card appears once its data is read.
 */
function useTargetInSight(anchor: string | undefined): void {
  useLayoutEffect(() => {
    if (anchor === undefined) return;
    const remeasure = () => {
      findAnchor(anchor)?.scrollIntoView(SCROLL);
      window.dispatchEvent(new Event('resize'));
    };
    remeasure();
    const observer = new ResizeObserver(remeasure);
    for (let el = findAnchor(anchor); el; el = el.parentElement) observer.observe(el);
    const onScroll = (event: Event) => {
      if (event.target !== document) remeasure();
    };
    window.addEventListener('scroll', onScroll, true);
    return () => {
      observer.disconnect();
      window.removeEventListener('scroll', onScroll, true);
    };
  }, [anchor]);
}

/**
 * Runs the guided tours (#1471). Mounted once, around the signed-in shell.
 *
 * A tour covers the page, so it opens from `startTour` and from nothing else: not from the URL, not
 * from what is stored, not on a first visit.
 */
export function TourProvider({ children }: { children: ReactNode }) {
  const { t } = useTranslation();
  const { message } = AntdApp.useApp();
  const navigate = useNavigate();
  const location = useLocation();
  const { pathname } = location;
  const { markTourSeen } = useOnboardingState();
  const tooNarrow = useMediaQuery(TOO_NARROW_FOR_TOURS);
  const textId = useId();

  const [active, setActive] = useState<ActiveTour | null>(null);
  const [current, setCurrent] = useState(0);
  const frameRef = useRef(0);
  const requestRef = useRef<(TourRequest & { key: string }) | null>(null);

  // A tour belongs to its page. Done while rendering, so that the next page never shows the mask.
  if (active && (active.def.route !== pathname || tooNarrow)) setActive(null);

  const closeTour = useCallback(() => {
    cancelAnimationFrame(frameRef.current);
    requestRef.current = null;
    setActive(null);
  }, []);

  /** Waits for the page to be ready, then opens. The page of the tour is the current one. */
  const openWhenReady = useCallback(
    (request: TourRequest) => {
      const deadline = performance.now() + WAIT_MS;
      const look = () => {
        if (!pageReady(request.def) && performance.now() < deadline) {
          frameRef.current = requestAnimationFrame(look);
          return;
        }
        const steps = resolveSteps(request.def);
        if (steps.length < MIN_STEPS) {
          void message.info(t('tour.unavailable'));
          return;
        }
        setCurrent(0);
        setActive({ ...request, steps });
      };
      frameRef.current = requestAnimationFrame(look);
    },
    [message, t],
  );

  // Leaving the page, or the app, ends the wait.
  useEffect(() => () => cancelAnimationFrame(frameRef.current), [pathname]);

  // The page a click asked for has arrived. The key says it is that navigation and no later one: a
  // form with unsaved changes asks first, and the user may stay there.
  useEffect(() => {
    const request = requestRef.current;
    if (!request || (location.state as { tourRequest?: string } | null)?.tourRequest !== request.key) {
      return;
    }
    requestRef.current = null;
    openWhenReady(request);
  }, [location, openWhenReady]);

  const startTour = useCallback(
    (id: TourId, returnFocusTo?: HTMLElement | null) => {
      const def = TOURS[id];
      if (tooNarrow) return;
      closeTour();
      const request: TourRequest = {
        id,
        def,
        returnFocusTo: returnFocusTo ?? (document.activeElement as HTMLElement | null),
      };
      if (pathname === def.route) {
        openWhenReady(request);
        return;
      }
      // Unique across reloads, because the browser keeps it with the history entry.
      const key = `${performance.timeOrigin + performance.now()}`;
      requestRef.current = { ...request, key };
      void navigate(def.route, { state: { tourRequest: key } });
    },
    [closeTour, navigate, openWhenReady, pathname, tooNarrow],
  );

  useTargetInSight(active?.steps[current]?.anchor);

  // However it closed, the focus went with the panel.
  useEffect(() => {
    if (!active) return;
    return () => {
      if (document.activeElement !== document.body) return;
      // What started the tour may be gone, as the welcome card is on another page.
      const { returnFocusTo } = active;
      const target = returnFocusTo?.isConnected
        ? returnFocusTo
        : document.getElementById('main-content');
      target?.focus();
    };
  }, [active]);

  const onClose = () => {
    // Closing it early counts too: the user knows the tour and where to find it.
    if (active) markTourSeen(active.id);
    closeTour();
  };

  const steps = active?.steps.map(({ anchor, titleKey, bodyKey, placement }, index): TourStepProps => {
    const nextButtonProps = {
      children: t(index === active.steps.length - 1 ? 'tour.controls.finish' : 'tour.controls.next'),
      className: NEXT_BUTTON,
      'aria-describedby': `${textId}-body ${textId}-progress`,
    };
    return {
      // Looked up each time, because the page may have replaced the element. Null centers the panel.
      target: () => findAnchor(anchor) as HTMLElement,
      placement,
      title: (
        <span id={`${textId}-title`} aria-live="polite">
          {t(titleKey)}
        </span>
      ),
      description: (
        <StepText id={`${textId}-body`} titleId={`${textId}-title`} step={index}>
          {t(bodyKey)}
        </StepText>
      ),
      // Set per step, because Ant Design ignores it on the tour itself.
      scrollIntoViewOptions: SCROLL,
      closable: { 'aria-label': t('common.close') },
      prevButtonProps: { children: t('tour.controls.previous') },
      nextButtonProps,
    };
  });

  const value = useMemo(
    () => ({ activeTourId: active?.id ?? null, startTour, closeTour }),
    [active, startTour, closeTour],
  );

  return (
    <TourContext.Provider value={value}>
      {children}
      {steps && (
        <Tour
          open
          steps={steps}
          current={current}
          onChange={setCurrent}
          // Also called by the Finish button.
          onClose={onClose}
          // The tour only points. A click on the target would act, or leave the page.
          disabledInteraction
          indicatorsRender={(step, total) => (
            <span id={`${textId}-progress`} className="muted u-text-xs" aria-live="polite">
              {t('tour.controls.progress', { current: step + 1, total })}
            </span>
          )}
        />
      )}
    </TourContext.Provider>
  );
}
