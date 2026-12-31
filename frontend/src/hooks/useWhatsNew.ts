import { useCallback, useEffect, useMemo, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { APP_VERSION } from '@/config/version';
import { WHATS_NEW, type WhatsNewRelease } from '@/config/whatsNew';
import { useGettingStarted } from '@/hooks/useGettingStarted';
import { useOnboardingState } from '@/hooks/useOnboardingState';
import { useAuthStore } from '@/store/authStore';
import { navEntryVisible } from '@/utils/personas';
import { compareVersions, parseVersion, type Version } from '@/utils/semver';

export interface WhatsNew {
  /** The releases to announce, newest first. */
  unseen: readonly WhatsNewRelease[];
  /** Every release this user can read about, newest first. */
  releases: readonly WhatsNewRelease[];
  /** Whether the stored preferences are read. Until then both lists are empty, whatever they say. */
  ready: boolean;
  markSeen: () => void;
}

const NONE: readonly WhatsNewRelease[] = [];

const isNewer = ({ version }: WhatsNewRelease, than: Version): boolean => {
  const parsed = parseVersion(version);
  return parsed !== null && compareVersions(parsed, than) > 0;
};

/**
 * What changed for the signed-in user since the version they last saw (#1473). It reads the stored
 * preferences and the cache only. `WhatsNewProvider` calls it once; everything else asks the provider.
 *
 * A build older than every bundled release, as on `main` and in the e2e stacks, has nothing to say
 * and writes nothing.
 */
export function useWhatsNew(): WhatsNew {
  const { t } = useTranslation();
  const user = useAuthStore((s) => s.user);
  const { state, ready, markWhatsNewSeen } = useOnboardingState();
  const welcome = useGettingStarted({ fetch: false });

  const { running, shipped } = useMemo(() => {
    const version = parseVersion(APP_VERSION);
    return {
      running: version,
      shipped: version ? WHATS_NEW.filter((release) => !isNewer(release, version)) : NONE,
    };
  }, []);
  const active = ready && user !== null && running !== null && shipped.length > 0;

  const releases = useMemo(
    () =>
      active
        ? shipped
            .map((release) => ({
              ...release,
              items: release.items.filter(
                ({ navId }) => navId === undefined || navEntryVisible(user, t, navId),
              ),
            }))
            .filter(({ items }) => items.length > 0)
        : NONE,
    [active, shipped, user, t],
  );

  const storedSeen = state.whats_new_seen;
  const seen = useMemo(
    () => (storedSeen === undefined ? null : parseVersion(storedSeen)),
    [storedSeen],
  );
  // After a rollback the stored version is the newer one. It stays, or the next upgrade would
  // announce the same release again.
  const behind = active && (seen === null || compareVersions(seen, running) < 0);

  // Someone still at their first steps gets the welcome card, not a list of changes. A card brought
  // back from the Help menu does not make its user a new one.
  const firstVisit = seen === null && state.welcome_dismissed === undefined;
  const undecided = firstVisit && !welcome.checked;
  const newcomer = firstVisit && welcome.checked && welcome.visible;

  const unseen = useMemo(() => {
    if (undecided || newcomer) return NONE;
    return seen === null ? releases : releases.filter((release) => isNewer(release, seen));
  }, [undecided, newcomer, seen, releases]);

  const markSeen = useCallback(() => {
    if (behind) markWhatsNewSeen(running.join('.'));
  }, [behind, running, markWhatsNewSeen]);

  const stampDue = behind && (releases.length === 0 || (!undecided && unseen.length === 0));
  // Once: a write that failed makes the stamp due again, and would otherwise be repeated forever.
  const stamped = useRef(false);
  useEffect(() => {
    if (!stampDue || stamped.current) return;
    stamped.current = true;
    markSeen();
  }, [stampDue, markSeen]);

  return { unseen, releases, ready, markSeen };
}
