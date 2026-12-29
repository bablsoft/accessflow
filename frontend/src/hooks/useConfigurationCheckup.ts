import { useQuery } from '@tanstack/react-query';
import { configurationCheckupKeys, getConfigurationCheckup } from '@/api/admin';
import { usePermission } from '@/utils/permissions';

/**
 * The configuration checkup (#1462), for holders of `SETUP_PROGRESS_VIEW` only: without the
 * permission no request is sent, rather than one the server refuses.
 */
export function useConfigurationCheckup() {
  return useQuery({
    queryKey: configurationCheckupKeys.current(),
    queryFn: getConfigurationCheckup,
    enabled: usePermission('SETUP_PROGRESS_VIEW'),
    // Every call evaluates all checks on the server, so returning to the browser tab does not
    // repeat it within a minute. Opening a page does: an admin comes back from the very page that
    // changed the answer. The previous result stays on screen meanwhile.
    staleTime: 60_000,
    refetchOnMount: 'always',
  });
}
