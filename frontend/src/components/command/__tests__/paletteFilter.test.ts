import { describe, expect, it } from 'vitest';
import { paletteFilter } from '../paletteFilter';

const AUDIT = 'page Audit log Compliance';

describe('paletteFilter (#1479)', () => {
  it('always counts what the server found, all at one score', () => {
    expect(paletteFilter('entity:query:1', 'from orders')).toBe(1);
    expect(paletteFilter('entity:user:2', 'zzz')).toBe(1);
  });

  it.each(['audit', 'log', 'audlog', 'audt', 'compliance'])('matches a page on "%s"', (text) => {
    expect(paletteFilter(AUDIT, text)).toBeGreaterThan(0);
  });

  it('drops a page that only has the letters scattered over it', () => {
    expect(paletteFilter('page OAuth providers Identity', 'orders')).toBe(0);
    expect(paletteFilter(AUDIT, 'zzz')).toBe(0);
  });
});
