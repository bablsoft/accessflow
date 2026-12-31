import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { TourContext } from '@/components/tour/tourContext';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import '@/i18n';
import type { GettingStarted, GettingStartedStep } from '@/hooks/useGettingStarted';
import type { OnboardingState } from '@/types/api';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';

const { gettingStarted, onboarding, countsMock, dismissWelcome, startTour } = vi.hoisted(() => ({
  gettingStarted: { current: null as unknown },
  onboarding: { current: {} as unknown },
  countsMock: vi.fn(),
  dismissWelcome: vi.fn(),
  startTour: vi.fn(),
}));

vi.mock('@/hooks/useGettingStarted', () => ({ useGettingStarted: () => gettingStarted.current }));
vi.mock('@/hooks/useOnboardingState', () => ({
  useOnboardingState: () => ({ state: onboarding.current, ready: true, dismissWelcome }),
}));
vi.mock('@/hooks/usePendingReviewCounts', () => ({ usePendingReviewCounts: countsMock }));

const { GettingStartedCard } = await import('../GettingStartedCard');

const REQUESTER = /This is where you work with your databases/;
const REVIEWER = /You review other people's requests/;
const ADMIN = /You administer AccessFlow/;

const access: GettingStartedStep = {
  id: 'datasource_access',
  labelKey: 'onboarding.steps.datasource_access',
  done: false,
  to: '/access-requests',
};
const query: GettingStartedStep = {
  id: 'first_query',
  labelKey: 'onboarding.steps.first_query',
  done: false,
  to: '/editor',
};
const review: GettingStartedStep = {
  id: 'review_queue',
  labelKey: 'onboarding.steps.review_queue',
  done: false,
  to: '/reviews',
};
const editorTour: GettingStartedStep = {
  id: 'editor_tour',
  labelKey: 'onboarding.steps.editor_tour',
  done: false,
  tour: 'editor',
};
const reviewsTour: GettingStartedStep = {
  id: 'reviews_tour',
  labelKey: 'onboarding.steps.reviews_tour',
  done: false,
  tour: 'reviews',
};

function Probe() {
  const navigate = useNavigate();
  return (
    <>
      <div data-testid="path">{useLocation().pathname}</div>
      <button type="button" onClick={() => navigate('/dashboard')}>
        to the dashboard
      </button>
    </>
  );
}

function renderCard(
  value: Partial<Omit<GettingStarted, 'personas'>> & { personas?: Partial<GettingStarted['personas']> },
  state: OnboardingState = {},
) {
  gettingStarted.current = {
    visible: true,
    steps: [],
    ...value,
    personas: { requester: false, reviewer: false, admin: false, ...value.personas },
  };
  onboarding.current = { steps: [], tours_seen: [], ...state };
  render(
    <MemoryRouter initialEntries={['/dashboard']}>
      <TourContext.Provider value={{ activeTourId: null, startTour, closeTour: vi.fn() }}>
        <GettingStartedCard />
      </TourContext.Provider>
      <Probe />
    </MemoryRouter>,
  );
  return screen.queryByLabelText('Getting started');
}

describe('GettingStartedCard', () => {
  const scrollIntoView = vi.fn();

  beforeEach(() => {
    countsMock.mockReset().mockReturnValue({ total: 0 });
    dismissWelcome.mockReset();
    startTour.mockReset();
    scrollIntoView.mockReset();
    Element.prototype.scrollIntoView = scrollIntoView;
    useAuthStore.setState({
      user: {
        id: 'u-1',
        email: 'dana@example.com',
        display_name: 'Dana',
        role: 'ANALYST',
        role_id: null,
        permissions: [],
        auth_provider: 'LOCAL',
        totp_enabled: false,
        platform_admin: false,
        preferred_language: null,
      },
    });
  });

  afterEach(() => {
    // jsdom has none of its own.
    delete (Element.prototype as Partial<Element>).scrollIntoView;
  });

  it('renders nothing while the card is not due', () => {
    expect(renderCard({ visible: false, steps: [access] })).toBeNull();
    expect(countsMock).not.toHaveBeenCalled();
  });

  it.each([
    [{ requester: true }, [REQUESTER], [REVIEWER, ADMIN]],
    [{ reviewer: true }, [REVIEWER], [REQUESTER, ADMIN]],
    [{ requester: true, reviewer: true }, [REQUESTER, REVIEWER], [ADMIN]],
    [{ requester: true, reviewer: true, admin: true }, [REQUESTER, REVIEWER, ADMIN], []],
  ])('greets the user with a sentence per persona: %o', (personas, shown, hidden) => {
    const card = within(renderCard({ personas, steps: [access] })!);
    expect(card.getByText('Welcome to AccessFlow, Dana').tagName).toBe('H2');
    shown.forEach((text) => expect(card.getByText(text)).toBeInTheDocument());
    hidden.forEach((text) => expect(card.queryByText(text)).toBeNull());
  });

  it.each([undefined, null, ''])('greets by e-mail address without a name: %o', (name) => {
    // The server leaves the field out when the name was never given.
    useAuthStore.setState((s) => ({
      user: { ...s.user!, display_name: name as unknown as string },
    }));
    const card = within(renderCard({ personas: { requester: true }, steps: [access] })!);
    expect(card.getByText('Welcome to AccessFlow, dana@example.com')).toBeInTheDocument();
  });

  it('says that a done step is done, and offers an action for an open one only', () => {
    const card = renderCard({ steps: [{ ...access, done: true }, query] })!;
    const [first, second] = [...card.querySelectorAll('li')].map((li) => within(li));
    expect(first!.getByText('Get access to a datasource')).toBeInTheDocument();
    expect(first!.getByText('Done')).toBeInTheDocument();
    expect(first!.queryByText('Request access')).toBeNull();
    expect(second!.queryByText('Done')).toBeNull();
    expect(second!.getByText('Open editor').closest('button')).not.toBeNull();
  });

  it.each([
    [access, 'Request access'],
    [query, 'Open editor'],
    [review, 'Open queue'],
  ])('opens the page of the step $id', (step, action) => {
    const card = renderCard({ steps: [step] })!;
    fireEvent.click(within(card).getByText(action));
    expect(screen.getByTestId('path')).toHaveTextContent(step.to!);
    expect(startTour).not.toHaveBeenCalled();
  });

  it.each([
    [editorTour, 'Tour the editor'],
    [reviewsTour, 'Tour the queue'],
  ])('starts the tour of the step $id, which opens its page', (step, action) => {
    const card = renderCard({ steps: [step] })!;
    fireEvent.click(within(card).getByText(action));
    expect(startTour).toHaveBeenCalledExactlyOnceWith(step.tour);
    expect(screen.getByTestId('path')).toHaveTextContent('/dashboard');
  });

  it('has no link in it, which e2e specs would take for one of the sidebar', () => {
    const card = renderCard({ personas: { requester: true }, steps: [access, query, editorTour, review, reviewsTour] })!;
    expect(within(card).queryAllByRole('link')).toEqual([]);
  });

  it('shows the hint of a step', () => {
    const hintKey = 'onboarding.steps.datasource_access_pending';
    const card = renderCard({ steps: [{ ...access, hintKey }] })!;
    expect(
      within(card).getByText('You have an access request waiting for a decision.'),
    ).toBeInTheDocument();
  });

  it('counts the waiting reviews only while the review step is open', () => {
    renderCard({ steps: [query, { ...review, done: true }] });
    expect(countsMock).not.toHaveBeenCalled();
  });

  it.each([
    [1, '1 request is waiting for you.'],
    [4, '4 requests are waiting for you.'],
  ])('tells how many reviews are waiting: %i', (total, text) => {
    countsMock.mockReturnValue({ total });
    const card = renderCard({ steps: [review] })!;
    expect(within(card).getByText(text)).toBeInTheDocument();
  });

  it('has no hint while no review is waiting', () => {
    const card = renderCard({ steps: [review] })!;
    expect(within(card).queryByText(/waiting for you/)).toBeNull();
  });

  it('is dismissed with its button', () => {
    const card = renderCard({ steps: [access] })!;
    fireEvent.click(within(card).getByText('Dismiss'));
    expect(dismissWelcome).toHaveBeenCalledTimes(1);
  });

  describe('the tour', () => {
    const permissions = (list: string[]) =>
      useAuthStore.setState((s) => ({ user: { ...s.user!, permissions: list } }));

    it('starts from its button, and returns the focus to the card', () => {
      permissions(SYSTEM_ROLE_PERMISSIONS.ANALYST);
      const card = renderCard({ steps: [access] })!;
      fireEvent.click(within(card).getByText('Take the tour'));
      expect(startTour).toHaveBeenCalledExactlyOnceWith('dashboard', card);
      card.focus();
      expect(card).toHaveFocus();
    });

    it('is not offered again once it is seen', () => {
      permissions(SYSTEM_ROLE_PERMISSIONS.ANALYST);
      const card = renderCard({ steps: [access] }, { tours_seen: ['dashboard'] })!;
      expect(within(card).queryByText('Take the tour')).toBeNull();
    });

    it('is still offered when another tour is seen', () => {
      permissions(SYSTEM_ROLE_PERMISSIONS.ANALYST);
      const card = renderCard({ steps: [access] }, { tours_seen: ['editor'] })!;
      expect(within(card).getByText('Take the tour')).toBeInTheDocument();
    });

    it('is not offered on a narrow screen', () => {
      permissions(SYSTEM_ROLE_PERMISSIONS.ANALYST);
      const media = vi.spyOn(window, 'matchMedia').mockReturnValue({
        matches: true,
        addEventListener: () => undefined,
        removeEventListener: () => undefined,
      } as unknown as MediaQueryList);
      const card = renderCard({ steps: [access] })!;
      expect(within(card).queryByText('Take the tour')).toBeNull();
      media.mockRestore();
    });
  });

  it('does not move the page by itself', () => {
    renderCard({ steps: [access] });
    expect(scrollIntoView).not.toHaveBeenCalled();
  });

  it('comes into view each time it is brought back, also on the same page', () => {
    renderCard({ steps: [access] }, { welcome_dismissed: false });
    expect(scrollIntoView).toHaveBeenCalledTimes(1);
    fireEvent.click(screen.getByText('to the dashboard'));
    expect(scrollIntoView).toHaveBeenCalledTimes(2);
  });
});
