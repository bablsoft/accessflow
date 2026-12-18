import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const here = path.dirname(fileURLToPath(import.meta.url));
const app = readFileSync(path.resolve(here, '../../../App.tsx'), 'utf8');

describe('network zones route', () => {
  it('is guarded by NETWORK_ZONE_MANAGE, the permission the backend checks', () => {
    const start = app.indexOf('path="/admin/network-zones"');
    expect(start).toBeGreaterThan(-1);
    const guard = /requirePermission=\{'([A-Z_]+)'\}/.exec(app.slice(start, start + 400));
    expect(guard?.[1]).toBe('NETWORK_ZONE_MANAGE');
  });
});
