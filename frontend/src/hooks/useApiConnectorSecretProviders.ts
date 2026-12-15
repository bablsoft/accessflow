import { useQuery } from '@tanstack/react-query';
import { apiConnectorKeys, getApiConnectorSecretProviders } from '@/api/apiConnectors';
import type { SecretProvider } from '@/types/api';

/**
 * Secret-store providers enabled for API connector credentials (#1018). Deployment config that
 * only changes with a backend restart, so a long staleTime avoids refetch churn across the forms.
 */
export function useApiConnectorSecretProviders(): SecretProvider[] {
  const query = useQuery({
    queryKey: apiConnectorKeys.secretProviders(),
    queryFn: getApiConnectorSecretProviders,
    staleTime: 10 * 60_000,
  });
  return query.data?.providers ?? [];
}
