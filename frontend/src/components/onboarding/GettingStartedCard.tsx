import { useEffect, useRef } from 'react';
import { CheckCircleFilled } from '@ant-design/icons';
import { Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { useAvailableTours, useTour } from '@/components/tour/useTour';
import { useGettingStarted } from '@/hooks/useGettingStarted';
import { useOnboardingState } from '@/hooks/useOnboardingState';
import { usePendingReviewCounts } from '@/hooks/usePendingReviewCounts';
import { useAuthStore } from '@/store/authStore';
import { userDisplay } from '@/utils/userDisplay';
import './getting-started-card.css';

/** A component of its own, because the counts poll: only while the hint can be on screen. */
function ReviewQueueHint() {
  const { t } = useTranslation();
  const { total } = usePendingReviewCounts();
  if (total === 0) return null;
  return (
    <span className="af-getting-started-hint">
      {t('onboarding.steps.review_queue_waiting', { count: total })}
    </span>
  );
}

/**
 * The welcome card at the top of the dashboard (#1470): what this user can do here, and their first
 * steps. It is part of the page and never covers it.
 */
export function GettingStartedCard() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { key: visit } = useLocation();
  const user = useAuthStore((s) => s.user);
  const { visible, personas, steps } = useGettingStarted();
  const { state, dismissWelcome } = useOnboardingState();
  const cardRef = useRef<HTMLElement>(null);
  const { startTour } = useTour();
  const tourOffered = useAvailableTours().some(({ id }) => id === 'dashboard');

  // The Help menu can bring the card back while the user is further down this page. It navigates
  // here each time it is chosen, which changes `visit`.
  const restored = visible && state.welcome_dismissed === false;
  useEffect(() => {
    if (restored) cardRef.current?.scrollIntoView({ block: 'nearest' });
  }, [restored, visit]);

  if (!visible || !user) return null;

  return (
    <section
      ref={cardRef}
      className="af-getting-started"
      aria-label={t('onboarding.card_aria')}
      tabIndex={-1}
    >
      <header className="af-getting-started-header">
        <h2 className="af-getting-started-title">
          {t('onboarding.welcome.title', { name: userDisplay(user.display_name, user.email) })}
        </h2>
        <div className="af-getting-started-actions">
          {tourOffered && !state.tours_seen.includes('dashboard') && (
            // The button is gone once the tour is seen, so the focus comes back to the card.
            <Button size="small" onClick={() => startTour('dashboard', cardRef.current)}>
              {t('onboarding.take_tour')}
            </Button>
          )}
          <Button size="small" type="text" onClick={dismissWelcome}>
            {t('onboarding.dismiss')}
          </Button>
        </div>
      </header>
      <div className="af-getting-started-intro">
        {personas.requester && <p>{t('onboarding.welcome.requester')}</p>}
        {personas.reviewer && <p>{t('onboarding.welcome.reviewer')}</p>}
        {personas.admin && <p>{t('onboarding.welcome.admin')}</p>}
      </div>
      {steps.length > 0 && (
        // Safari drops the list role from a list without markers.
        <ol className="af-getting-started-steps" role="list">
          {steps.map((step, index) => (
            <li key={step.id} className={`af-getting-started-step${step.done ? ' done' : ''}`}>
              <span className="af-getting-started-marker" aria-hidden="true">
                {step.done ? <CheckCircleFilled /> : index + 1}
              </span>
              <span className="af-getting-started-text">
                <span className="af-getting-started-label">{t(step.labelKey)}</span>
                {step.hintKey && (
                  <span className="af-getting-started-hint">{t(step.hintKey)}</span>
                )}
                {step.id === 'review_queue' && !step.done && <ReviewQueueHint />}
              </span>
              {step.done ? (
                <span className="af-getting-started-done">{t('onboarding.step_done')}</span>
              ) : (
                // A button, not a link: e2e specs find the sidebar's links by a part of their name.
                <Button
                  size="small"
                  type="primary"
                  onClick={() => (step.tour ? startTour(step.tour) : navigate(step.to))}
                >
                  {t(`onboarding.step_action.${step.id}`)}
                </Button>
              )}
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}
