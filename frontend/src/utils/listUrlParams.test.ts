import { describe, expect, it } from 'vitest';
import {
  clientSide,
  createdSortParam,
  enumParam,
  instantParam,
  isUuid,
  pageParam,
  readListParams,
  textParam,
  uuidParam,
  writeListParams,
} from './listUrlParams';

const ID = '3f2b8c1e-0a4d-4c55-9f3e-1b2a3c4d5e6f';

const SPEC = {
  status: enumParam(['OPEN', 'CLOSED'] as const),
  risk: clientSide(enumParam(['LOW'] as const)),
  owner: uuidParam(),
  name: textParam(),
  from: instantParam(),
  sort: createdSortParam(),
  page: pageParam(),
};

const DEFAULTS = {
  status: null,
  risk: null,
  owner: null,
  name: '',
  from: null,
  sort: 'createdAt,desc',
  page: 0,
};

const read = (query: string) => readListParams(new URLSearchParams(query), SPEC);
const write = (query: string, patch: Parameters<typeof writeListParams<typeof SPEC>>[2]) =>
  writeListParams(new URLSearchParams(query), SPEC, patch).toString();

describe('readListParams', () => {
  it('gives the defaults for an empty URL', () => {
    expect(read('')).toEqual(DEFAULTS);
  });

  it('reads every parameter', () => {
    expect(
      read(
        `status=OPEN&risk=LOW&owner=${ID}&name=%20etl%20&from=2026-05-01T00:00:00Z&sort=createdAt,asc&page=3`,
      ),
    ).toEqual({
      status: 'OPEN',
      risk: 'LOW',
      owner: ID,
      name: 'etl',
      from: '2026-05-01T00:00:00.000Z',
      sort: 'createdAt,asc',
      page: 3,
    });
  });

  it.each([
    'status=open',
    'status=',
    'owner=sa-1',
    `owner=${ID}0`,
    'name=%20%20',
    'name=a%00b',
    `name=${'x'.repeat(201)}`,
    'from=yesterday',
    'from=2026-05-01',
    'from=2026-13-01T00:00:00Z',
    'from=2026-05-01T00:00:00',
    'sort=',
    'sort=id,asc',
    'page=-1',
    'page=1.5',
    'page=two',
    'page=2147483648',
  ])('falls back to the default for %s', (query) => {
    expect(read(query)).toEqual(DEFAULTS);
  });
});

describe('writeListParams', () => {
  it('leaves defaults out and keeps parameters it does not own', () => {
    expect(write('tab=queries', { status: 'OPEN', name: 'etl' })).toBe(
      'tab=queries&status=OPEN&name=etl',
    );
    expect(write('tab=queries&status=OPEN&sort=createdAt%2Casc', { status: null, sort: 'createdAt,desc' })).toBe(
      'tab=queries',
    );
  });

  it('returns to the first page, unless the patch sets the page', () => {
    expect(write('page=4', { status: 'OPEN' })).toBe('status=OPEN');
    expect(write('page=4', { status: 'OPEN', page: 2 })).toBe('page=2&status=OPEN');
    expect(write('page=4', { page: 0 })).toBe('');
  });

  it('keeps the page for a client-side filter only', () => {
    expect(write('page=4', { risk: 'LOW' })).toBe('page=4&risk=LOW');
    expect(write('page=4', { risk: 'LOW', status: 'OPEN' })).toBe('risk=LOW&status=OPEN');
  });

  it('drops a value that could not be read back, and a name the spec lacks', () => {
    expect(write(`owner=${ID}`, { owner: 'sa-1' })).toBe('');
    expect(write('', { nope: 'x' } as never)).toBe('');
  });
});

describe('isUuid', () => {
  it('accepts either case and nothing around the id', () => {
    expect(isUuid(ID.toUpperCase())).toBe(true);
    expect(isUuid(` ${ID}`)).toBe(false);
    expect(isUuid('')).toBe(false);
  });

  it('textParam drops a value longer than its own limit', () => {
    const q = textParam(3);
    const read = (value: string) => readListParams(new URLSearchParams({ q: value }), { q });
    expect(read('abc').q).toBe('abc');
    expect(read('abcd').q).toBe('');
  });
});
