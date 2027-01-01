import { App } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { dashboardKeys, fetchDigestSubscription, setDigestSubscription } from '@/api/dashboard';
import { dashboardErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';

/** The weekly dashboard digest opt-in, shared by the dashboard and the profile page. */
export function useDigestSubscription() {
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey: dashboardKeys.digestSubscription(),
    queryFn: fetchDigestSubscription,
  });
  const mutation = useMutation({
    mutationFn: (enabled: boolean) => setDigestSubscription(enabled),
    onSuccess: (data) => {
      queryClient.setQueryData(dashboardKeys.digestSubscription(), data);
    },
    onError: (err) => showApiError(message, err, dashboardErrorMessage),
  });
  return { query, mutation };
}
