import type { Datasource } from '@/types/api';

export interface DatasourceGroups {
  favorites: Datasource[];
  recent: Datasource[];
  rest: Datasource[];
}

const byName = (a: Datasource, b: Datasource) => a.name.localeCompare(b.name);

/**
 * Puts each datasource in the first group that claims it: favourites by name, recents in the order
 * given, the rest by name. An id that is not among `datasources` is dropped: that list is what the
 * user may see, so a stale or foreign id shows nothing.
 */
export function groupDatasources(
  datasources: readonly Datasource[],
  favorites: readonly string[],
  recent: readonly string[],
): DatasourceGroups {
  const remaining = new Map(datasources.map((ds) => [ds.id, ds]));
  const take = (ids: readonly string[]) =>
    ids.flatMap((id) => {
      const ds = remaining.get(id);
      remaining.delete(id);
      return ds ? [ds] : [];
    });
  return {
    favorites: take(favorites).sort(byName),
    recent: take(recent),
    rest: [...remaining.values()].sort(byName),
  };
}
