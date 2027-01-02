import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  DURATION_MS,
  PALETTE_CSS_VARS,
  darkPalette,
  lightPalette,
  type Palette,
} from '../palette';
import { contrast } from './contrast';

const css = readFileSync(resolve(__dirname, '../../styles/tokens.css'), 'utf8');

function parseBlock(selector: string): Record<string, string> {
  const start = css.indexOf(`${selector} {`);
  expect(start).toBeGreaterThanOrEqual(0);
  const body = css.slice(start, css.indexOf('\n}', start));
  const vars: Record<string, string> = {};
  for (const match of body.matchAll(/(--[\w-]+):\s*([^;]+);/g)) {
    vars[match[1] as string] = (match[2] as string).trim();
  }
  return vars;
}

const light = parseBlock(':root');
const dark = { ...light, ...parseBlock("[data-theme='dark']") };

const themes: [string, Palette, Record<string, string>][] = [
  ['light', lightPalette, light],
  ['dark', darkPalette, dark],
];

const SURFACES = ['--bg', '--bg-elev', '--bg-sunken', '--bg-hover', '--bg-active'];
const SYNTAX = ['keyword', 'string', 'number', 'fn', 'comment', 'table', 'op'];

describe.each(themes)('%s tokens', (_name, palette, vars) => {
  it('match palette.ts', () => {
    for (const [key, cssVar] of Object.entries(PALETTE_CSS_VARS)) {
      expect(vars[cssVar], cssVar).toBe(palette[key as keyof Palette]);
    }
  });

  it('keep every text tier at WCAG AA on every surface', () => {
    for (const tier of ['--fg', '--fg-muted', '--fg-subtle', '--fg-faint']) {
      for (const surface of SURFACES) {
        const ratio = contrast(vars[tier] as string, vars[surface] as string);
        expect(ratio, `${tier} on ${surface}`).toBeGreaterThanOrEqual(4.5);
      }
    }
  });

  it('keep the risk and warning colours at WCAG AA on every surface', () => {
    for (const colour of ['--risk-low', '--risk-med', '--risk-high', '--risk-crit', '--status-warn']) {
      for (const surface of SURFACES) {
        const ratio = contrast(vars[colour] as string, vars[surface] as string);
        expect(ratio, `${colour} on ${surface}`).toBeGreaterThanOrEqual(4.5);
      }
    }
  });

  it('keep the SQL syntax colours at WCAG AA on the code surface', () => {
    for (const name of SYNTAX) {
      const ratio = contrast(vars[`--sql-${name}`] as string, vars['--bg-code'] as string);
      expect(ratio, `--sql-${name}`).toBeGreaterThanOrEqual(4.5);
    }
  });

  it('keep the outline of a form control visible (WCAG 1.4.11)', () => {
    for (const surface of ['--bg', '--bg-elev']) {
      const ratio = contrast(vars['--border-control'] as string, vars[surface] as string);
      expect(ratio, `on ${surface}`).toBeGreaterThanOrEqual(3);
    }
  });

  it('keep the accent readable as text, as a fill and on its own tint', () => {
    const pairs: [string, string][] = [
      ['--accent', '--bg'],
      ['--accent', '--bg-elev'],
      ['--accent', '--accent-bg'],
      ['--accent', '--accent-bg-hover'],
      ['--accent-strong', '--accent-bg'],
      ['--accent-hover', '--bg'],
      ['--accent-hover', '--bg-elev'],
      ['--accent-fg', '--accent'],
      ['--accent-fg', '--accent-hover'],
    ];
    for (const [fg, bg] of pairs) {
      const ratio = contrast(vars[fg] as string, vars[bg] as string);
      expect(ratio, `${fg} on ${bg}`).toBeGreaterThanOrEqual(4.5);
    }
  });

  it('keep status and risk text readable on its own tint', () => {
    for (const name of ['risk-low', 'risk-med', 'risk-high', 'risk-crit', 'status-info', 'status-warn', 'status-neutral']) {
      const ratio = contrast(vars[`--${name}`] as string, vars[`--${name}-bg`] as string);
      expect(ratio, name).toBeGreaterThanOrEqual(4.5);
    }
  });

  it('keep status and risk body text comfortably readable on its own tint', () => {
    for (const name of ['risk-low', 'risk-med', 'risk-high', 'risk-crit', 'status-info', 'status-warn', 'status-neutral']) {
      const ratio = contrast(vars[`--${name}-text`] as string, vars[`--${name}-bg`] as string);
      expect(ratio, `${name}-text`).toBeGreaterThanOrEqual(7);
    }
  });

  it('keep every status tint pale against the page so it reads as a tint, not a block', () => {
    for (const name of ['risk-low', 'risk-med', 'risk-high', 'risk-crit', 'status-info', 'status-warn']) {
      const ratio = contrast(vars[`--${name}-bg`] as string, vars['--bg-elev'] as string);
      expect(ratio, `${name}-bg`).toBeLessThan(1.25);
    }
  });
});

describe('motion tokens', () => {
  it('match the shared durations', () => {
    expect(light['--dur-1']).toBe(`${DURATION_MS.fast}ms`);
    expect(light['--dur-2']).toBe(`${DURATION_MS.base}ms`);
    expect(light['--dur-3']).toBe(`${DURATION_MS.slow}ms`);
  });
});
