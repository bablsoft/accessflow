import { App } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { dashboardKeys, fetchDigestSubscription, setDigestSubscription } from '@/api/dashboard';
import { dashboardErrorMessage } from '@/utils/apiErrors';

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
    // Braces matter: a returned toast is awaited, which keeps the mutation pending until it closes.
    onError: (err) => {
      message.error(dashboardErrorMessage(err));
    },
  });
  return { query, mutation };
}
