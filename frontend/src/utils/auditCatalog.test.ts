import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { AUDIT_ACTIONS, AUDIT_RESOURCE_TYPES } from './auditCatalog';

const AUDIT_API = resolve(
  __dirname,
  '../../../backend/src/main/java/com/bablsoft/accessflow/audit/api',
);

/** The constants of a Java enum as written, comments removed: `NAME` or `NAME("value")`. */
function enumConstants(name: string): string[] {
  const source = readFileSync(resolve(AUDIT_API, `${name}.java`), 'utf8')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/\/\/.*/g, '');
  const body = source.match(new RegExp(`enum ${name} \\{([^;}]*)`))?.[1] ?? '';
  return body
    .split(',')
    .map((constant) => constant.trim())
    .filter(Boolean);
}

// An unlisted value is missing from the filter, and a link that carries it opens unfiltered.
describe('audit log filters ↔ backend enums', () => {
  it('offers every AuditAction', () => {
    expect(AUDIT_ACTIONS).toEqual(enumConstants('AuditAction').sort());
  });

  it('offers every AuditResourceType by its stored value', () => {
    const stored = enumConstants('AuditResourceType').map(
      (constant) => constant.match(/^\w+\("(\w+)"\)$/)?.[1] ?? constant,
    );
    expect(AUDIT_RESOURCE_TYPES).toEqual(stored.sort());
  });
});
