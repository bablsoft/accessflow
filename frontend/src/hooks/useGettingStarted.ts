import { useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { accessRequestKeys, listMyAccessRequests } from '@/api/accessRequests';
import { dashboardKeys, fetchDashboardSummary } from '@/api/dashboard';
import { datasourceKeys, listDatasources } from '@/api/datasources';
import { useAvailableTours } from '@/components/tour/useTour';
import { useOnboardingState } from '@/hooks/useOnboardingState';
import { useAuthStore } from '@/store/authStore';
import type { TourId } from '@/types/api';
import { hasAnyPermission } from '@/utils/permissions';
import { navEntryVisible, resolvePersonas, type Personas } from '@/utils/personas';

export type GettingStartedStepId =
  | 'datasource_access'
  | 'first_query'
  | 'editor_tour'
  | 'review_queue'
  | 'reviews_tour';

/** Where a step leads: to a page, or into a guided tour. */
type StepTarget = { to: string; tour?: undefined } | { tour: TourId; to?: undefined };

export type GettingStartedStep = StepTarget & {
  id: GettingStartedStepId;
  labelKey: string;
  hintKey?: string;
  done: boolean;
};

export interface GettingStarted {
  visible: boolean;
  /** Whether `visible` is the final answer: false while a step is not checked, or could not be. */
  checked: boolean;
  personas: Personas;
  steps: GettingStartedStep[];
}

const NO_PERSONAS: Personas = { requester: false, reviewer: false, admin: false };

const DATASOURCE_PROBE = { size: 1 } as const;
// Only a pending one: the list also holds declined and expired requests.
const ACCESS_REQUEST_PROBE = { status: 'PENDING', size: 1 } as const;

/**
 * The first steps of the signed-in user (#1470), ticked from what they have already done. A step
 * whose page the sidebar does not offer them is left out, and so is one that could not be checked.
 *
 * With `fetch: false` it sends no request and goes by what the card on the dashboard has read.
 */
export function useGettingStarted({ fetch = true }: { fetch?: boolean } = {}): GettingStarted {
  const { t } = useTranslation();
  const user = useAuthStore((s) => s.user);
  const { state, ready } = useOnboardingState();
  const tours = useAvailableTours();

  const { personas, needsAccess, hasEditor } = useMemo(
    () => ({
      personas: user ? resolvePersonas(user, t) : NO_PERSONAS,
      // The holders of these two are listed every datasource there is. When they have none, there is
      // none to ask for either: the setup checklist tells them to add one.
      needsAccess:
        user !== null &&
        navEntryVisible(user, t, 'request-access') &&
        !hasAnyPermission(user, ['QUERY_ADMIN', 'DATASOURCE_MANAGE']),
      hasEditor: user !== null && navEntryVisible(user, t, 'editor'),
    }),
    [user, t],
  );

  const wanted = ready && state.welcome_dismissed !== true;

  const datasources = useQuery({
    queryKey: datasourceKeys.list(DATASOURCE_PROBE),
    queryFn: () => listDatasources(DATASOURCE_PROBE),
    enabled: fetch && wanted && needsAccess,
  });
  const noDatasource = datasources.data?.total_elements === 0;
  const pendingAccess = useQuery({
    queryKey: accessRequestKeys.mine(ACCESS_REQUEST_PROBE),
    queryFn: () => listMyAccessRequests(ACCESS_REQUEST_PROBE),
    enabled: fetch && wanted && needsAccess && noDatasource,
  });
  // The dashboard's own cache entry, so it costs no request.
  const summary = useQuery({
    queryKey: dashboardKeys.summary(),
    queryFn: fetchDashboardSummary,
    enabled: fetch && wanted && hasEditor,
  });

  const tourStep = (id: 'editor_tour' | 'reviews_tour', tour: TourId): GettingStartedStep[] =>
    tours.some((offered) => offered.id === tour)
      ? [{ id, labelKey: `onboarding.steps.${id}`, done: state.tours_seen.includes(tour), tour }]
      : [];

  const steps: GettingStartedStep[] = [];
  if (needsAccess && datasources.data) {
    steps.push({
      id: 'datasource_access',
      labelKey: 'onboarding.steps.datasource_access',
      ...(noDatasource &&
        (pendingAccess.data?.total_elements ?? 0) > 0 && {
          hintKey: 'onboarding.steps.datasource_access_pending',
        }),
      done: !noDatasource,
      to: '/access-requests',
    });
  }
  if (hasEditor && summary.data) {
    steps.push({
      id: 'first_query',
      labelKey: 'onboarding.steps.first_query',
      done: summary.data.status_counts.some(({ count }) => count > 0),
      to: '/editor',
    });
  }
  // Without a datasource the editor is an empty page, with nothing to point at.
  if (!noDatasource) steps.push(...tourStep('editor_tour', 'editor'));
  if (personas.reviewer) {
    steps.push({
      id: 'review_queue',
      labelKey: 'onboarding.steps.review_queue',
      done: state.steps.includes('review_queue'),
      to: '/reviews',
    });
  }
  steps.push(...tourStep('reviews_tour', 'reviews'));

  const settled =
    !(needsAccess && datasources.isPending) &&
    !(needsAccess && noDatasource && pendingAccess.isPending) &&
    !(hasEditor && summary.isPending);
  const checked =
    ready &&
    (!wanted ||
      (settled &&
        !(needsAccess && datasources.data === undefined) &&
        !(hasEditor && summary.data === undefined)));
  const restored = state.welcome_dismissed === false;
  // A tour not taken does not bring the card to someone who has long been at work here (#1472).
  const toDo = steps.some(({ done, tour }) => !done && tour === undefined);
  const hasPersona = personas.requester || personas.reviewer || personas.admin;

  return {
    visible: wanted && hasPersona && settled && (restored || toDo),
    checked,
    personas,
    steps,
  };
}
