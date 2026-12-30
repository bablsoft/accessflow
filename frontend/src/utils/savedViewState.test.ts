import { describe, expect, it } from 'vitest';
import {
  clientSide,
  createdSortParam,
  enumParam,
  instantParam,
  pageParam,
  readListParams,
  textParam,
  uuidParam,
} from './listUrlParams';
import { captureViewState, parseViewState, viewMatches } from './savedViewState';

const DS = '11111111-1111-4111-8111-111111111111';
const FILTERS = {
  status: enumParam(['OPEN', 'FAILED'] as const),
  datasource_id: uuidParam(),
  q: clientSide(textParam()),
  from: instantParam(),
  to: instantParam(),
  page: pageParam(),
};
const SORTED = { sort: createdSortParam(), page: pageParam() };
const values = (search: string) => readListParams(new URLSearchParams(search), FILTERS);

describe('captureViewState', () => {
  it('keeps the filters that are set, and never the dates, the page or a default', () => {
    const state = captureViewState(
      values('status=FAILED&q=alice&from=2026-05-01T00:00:00Z&to=2026-05-02T00:00:00Z&page=3'),
      ['risk'],
      FILTERS,
    );
    expect(state).toEqual({
      v: 1,
      filters: { status: 'FAILED', q: 'alice' },
      hidden_columns: ['risk'],
    });
  });

  it('names the sort on a list that has one, and no filters on a list without any', () => {
    const state = captureViewState(readListParams(new URLSearchParams('page=2'), SORTED), [], SORTED);
    expect(state).toEqual({ v: 1, filters: {}, sort: 'createdAt,desc', hidden_columns: [] });
  });
});

describe('parseViewState', () => {
  it('names every parameter a view can hold, so that applying it clears the others', () => {
    expect(
      parseViewState({ v: 1, filters: { status: 'FAILED' }, hidden_columns: ['risk'] }, FILTERS),
    ).toEqual({
      params: { status: 'FAILED', datasource_id: null, q: '' },
      hiddenColumns: ['risk'],
    });
    expect(parseViewState({ sort: 'createdAt,asc' }, SORTED).params).toEqual({ sort: 'createdAt,asc' });
  });

  it('reads a state without a version, or of a later one, field by field', () => {
    for (const v of [undefined, 2]) {
      expect(parseViewState({ v, filters: { datasource_id: DS }, added: 1 }, FILTERS).params)
        .toMatchObject({ datasource_id: DS });
    }
  });

  it('drops a retired value and ignores dates, a page and unknown names', () => {
    const { params } = parseViewState(
      {
        filters: {
          status: 'RETIRED',
          datasource_id: 'ds-1',
          q: 'kept',
          from: '2026-05-01T00:00:00Z',
          page: '4',
          other: 'x',
        },
      },
      FILTERS,
    );
    expect(params).toEqual({ status: null, datasource_id: null, q: 'kept' });
  });

  it.each([
    null,
    'text',
    [],
    { filters: [], hidden_columns: 'risk' },
    { filters: { status: 1, q: null, datasource_id: {} }, hidden_columns: [1, null] },
  ])('reads %j as the list without filters', (raw) => {
    expect(parseViewState(raw, FILTERS)).toEqual({
      params: { status: null, datasource_id: null, q: '' },
      hiddenColumns: [],
    });
  });
});

describe('viewMatches', () => {
  const hideable = ['risk', 'status'];
  const state = (filters: Record<string, string>, hidden: string[] = []) => ({
    v: 1,
    filters,
    hidden_columns: hidden,
  });

  it('ignores the order of filters and columns', () => {
    expect(
      viewMatches(
        state({ status: 'FAILED', q: 'a' }, ['risk', 'status']),
        state({ q: 'a', status: 'FAILED' }, ['status', 'risk']),
        FILTERS,
        hideable,
      ),
    ).toBe(true);
  });

  it('tells apart another filter, sort or hidden column', () => {
    expect(viewMatches(state({ q: 'a' }), state({ q: 'b' }), FILTERS, hideable)).toBe(false);
    expect(viewMatches(state({}, ['risk']), state({}), FILTERS, hideable)).toBe(false);
    expect(viewMatches({ sort: 'createdAt,asc' }, {}, SORTED, hideable)).toBe(false);
  });

  it('does not count what changes nothing on screen: a retired filter, an unknown column', () => {
    expect(viewMatches(state({ status: 'RETIRED' }, ['later']), {}, FILTERS, hideable)).toBe(true);
  });
});
