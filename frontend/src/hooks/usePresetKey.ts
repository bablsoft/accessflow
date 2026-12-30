import { useCallback, useState } from 'react';
import { useLocation, type Location } from 'react-router-dom';

export interface PresetKey {
  /** Changes when a navigation brings a new preset; `'blank'` before the first one. */
  key: string;
  /** Whether going to `next` would change the key. Give it to a guard that asks before that. */
  isReplacedBy: (next: Location) => boolean;
}

/**
 * Identifies the preset a page was last opened with (navigation state, query parameters), so a link
 * followed from the page itself is not ignored (#1479). A navigation without one keeps the key.
 * `isPreset` must be a constant: declare it outside the component.
 */
export function usePresetKey(isPreset: (location: Location) => boolean): PresetKey {
  const location = useLocation();
  const [presetKey, setPresetKey] = useState(isPreset(location) ? location.key : null);
  if (location.key !== presetKey && isPreset(location)) setPresetKey(location.key);
  const isReplacedBy = useCallback(
    (next: Location) => next.key !== presetKey && isPreset(next),
    [isPreset, presetKey],
  );
  return { key: presetKey ?? 'blank', isReplacedBy };
}
