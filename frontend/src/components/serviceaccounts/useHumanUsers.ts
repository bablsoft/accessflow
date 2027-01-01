import { useQuery } from '@tanstack/react-query';
import { listUserOptions, userKeys } from '@/api/admin';
import { userSelectOptions, type UserSelectOption } from '@/utils/userOptions';

/**
 * Options for the owner / principal pickers (#875): active people only — a service account can
 * neither own another account nor be named on behalf of, and the API refuses both.
 */
export function useHumanUserOptions(enabled: boolean): {
  options: UserSelectOption[];
  loading: boolean;
} {
  const query = useQuery({
    queryKey: userKeys.options(),
    queryFn: listUserOptions,
    enabled,
  });
  const users = (query.data ?? []).filter((user) => user.principal_type === 'HUMAN');
  return { options: userSelectOptions(users), loading: query.isLoading };
}
