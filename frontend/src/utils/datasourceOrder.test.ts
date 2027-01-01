import { describe, expect, it } from 'vitest';
import type { Datasource } from '@/types/api';
import { groupDatasources } from './datasourceOrder';

const ds = (id: string, name: string) => ({ id, name }) as Datasource;
const all = [ds('z', 'Zeta'), ds('b', 'Beta'), ds('a', 'alpha'), ds('g', 'Gamma')];
const names = (favorites: string[], recent: string[]) => {
  const groups = groupDatasources(all, favorites, recent);
  return Object.fromEntries(Object.entries(groups).map(([k, v]) => [k, v.map((d: Datasource) => d.name)]));
};

describe('groupDatasources', () => {
  it('sorts favourites and the rest by name and keeps the order of the recents', () => {
    expect(names(['z', 'b'], ['g'])).toEqual({
      favorites: ['Beta', 'Zeta'],
      recent: ['Gamma'],
      rest: ['alpha'],
    });
    expect(names([], ['g', 'a', 'z']).recent).toEqual(['Gamma', 'alpha', 'Zeta']);
  });

  it('lists a favourite that is also recent once, under the favourites', () => {
    expect(names(['a'], ['a', 'b'])).toEqual({
      favorites: ['alpha'],
      recent: ['Beta'],
      rest: ['Gamma', 'Zeta'],
    });
  });

  it('drops unknown and repeated ids', () => {
    expect(names(['gone', 'a', 'a'], ['b', 'gone', 'b'])).toEqual({
      favorites: ['alpha'],
      recent: ['Beta'],
      rest: ['Gamma', 'Zeta'],
    });
  });

  it('puts everything in the rest without shortcuts, and leaves its input alone', () => {
    const before = [...all];
    expect(names([], [])).toEqual({
      favorites: [],
      recent: [],
      rest: ['alpha', 'Beta', 'Gamma', 'Zeta'],
    });
    expect(all).toEqual(before);
  });
});
