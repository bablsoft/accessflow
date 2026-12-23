import { describe, expect, it } from 'vitest';
import {
  isDotPath,
  paginationDefaultsPatch,
  toPaginationConfig,
  toPaginationFormValues,
} from './apiPaginationForm';

describe('isDotPath', () => {
  it.each(['next', 'meta.next_cursor', 'data.items.0', ' meta.next '])('accepts %j', (path) => {
    expect(isDotPath(path)).toBe(true);
  });

  it.each(['', '$', '$.data', 'data[0]', 'data.*', 'a..b', '.a', 'a.', 'a b'])('refuses %j', (path) => {
    expect(isDotPath(path)).toBe(false);
  });
});

describe('toPaginationConfig', () => {
  const everything = {
    cursor_path: ' meta.next ',
    cursor_param: 'cursor',
    offset_param: 'offset',
    limit_param: 'limit',
    page_size: 100,
    items_path: ' data ',
    max_pages: 5,
  };

  it('is null without a strategy', () => {
    expect(toPaginationConfig(undefined)).toBeNull();
    expect(toPaginationConfig({ ...everything, strategy: null })).toBeNull();
  });

  it('keeps only the fields the strategy uses, trimmed', () => {
    expect(toPaginationConfig({ ...everything, strategy: 'CURSOR' })).toEqual({
      strategy: 'CURSOR',
      cursor_path: 'meta.next',
      cursor_param: 'cursor',
      items_path: 'data',
      max_pages: 5,
    });
    expect(toPaginationConfig({ ...everything, strategy: 'OFFSET' })).toEqual({
      strategy: 'OFFSET',
      offset_param: 'offset',
      limit_param: 'limit',
      page_size: 100,
      items_path: 'data',
      max_pages: 5,
    });
    expect(
      toPaginationConfig({ ...everything, strategy: 'LINK_HEADER', items_path: ' ', max_pages: null }),
    ).toEqual({ strategy: 'LINK_HEADER' });
  });

  it('round-trips a stored config', () => {
    const stored = { strategy: 'OFFSET', offset_param: 'o', limit_param: 'l', page_size: 10 } as const;
    expect(toPaginationConfig(toPaginationFormValues(stored))).toEqual(stored);
    expect(toPaginationFormValues(null).strategy).toBeNull();
  });
});

describe('paginationDefaultsPatch', () => {
  const stored = { strategy: 'CURSOR', cursor_path: 'next', cursor_param: 'cursor' } as const;

  it('sends nothing when the default did not change', () => {
    expect(paginationDefaultsPatch(toPaginationFormValues(stored), stored)).toEqual({});
    expect(paginationDefaultsPatch(toPaginationFormValues(null), null)).toEqual({});
    expect(paginationDefaultsPatch(undefined, undefined)).toEqual({});
  });

  it('is not misled by the key order of the stored config', () => {
    const reordered = { cursor_param: 'cursor', cursor_path: 'next', strategy: 'CURSOR' } as const;
    expect(paginationDefaultsPatch(toPaginationFormValues(stored), reordered)).toEqual({});
  });

  it('sends a changed default and clears it with an empty object', () => {
    expect(
      paginationDefaultsPatch({ ...toPaginationFormValues(stored), max_pages: 3 }, stored),
    ).toEqual({ pagination_defaults: { ...stored, max_pages: 3 } });
    expect(paginationDefaultsPatch({ strategy: null }, stored)).toEqual({ pagination_defaults: {} });
  });
});
