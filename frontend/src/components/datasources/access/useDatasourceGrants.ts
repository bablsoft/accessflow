import { useQuery } from '@tanstack/react-query';
import { datasourceKeys, listGroupPermissions, listPermissions } from '@/api/datasources';

/** The user and group grants on one datasource. Callers on the same page share the requests. */
export function useDatasourceGrants(dsId: string) {
  const users = useQuery({
    queryKey: datasourceKeys.permissions(dsId),
    queryFn: () => listPermissions(dsId),
  });
  const groups = useQuery({
    queryKey: datasourceKeys.groupPermissions(dsId),
    queryFn: () => listGroupPermissions(dsId),
  });
  return { users, groups };
}
