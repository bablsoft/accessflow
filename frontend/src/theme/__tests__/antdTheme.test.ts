import { describe, it, expect } from 'vitest';
import { theme } from 'antd';
import { lightTheme, darkTheme } from '../antdTheme';
import { darkPalette, lightPalette } from '../palette';
import { contrast } from './contrast';

describe('antdTheme', () => {
  describe('lightTheme', () => {
    it('uses the default algorithm', () => {
      expect(lightTheme.algorithm).toBe(theme.defaultAlgorithm);
    });

    it('exposes the af cssVar key', () => {
      expect(lightTheme.cssVar).toEqual({ key: 'af' });
    });

    it('defines all four text-tier colors', () => {
      const t = lightTheme.token!;
      expect(t.colorText).toBeTruthy();
      expect(t.colorTextSecondary).toBeTruthy();
      expect(t.colorTextTertiary).toBeTruthy();
      expect(t.colorTextQuaternary).toBeTruthy();
    });
  });

  describe('darkTheme', () => {
    it('uses the dark algorithm', () => {
      expect(darkTheme.algorithm).toBe(theme.darkAlgorithm);
    });

    it('exposes the af cssVar key', () => {
      expect(darkTheme.cssVar).toEqual({ key: 'af' });
    });

    it('defines all four text-tier colors', () => {
      const t = darkTheme.token!;
      expect(t.colorText).toBeTruthy();
      expect(t.colorTextSecondary).toBeTruthy();
      expect(t.colorTextTertiary).toBeTruthy();
      expect(t.colorTextQuaternary).toBeTruthy();
    });

    it('labels primary buttons with the dark accent foreground', () => {
      expect(darkTheme.components?.Button?.primaryColor).toBe('#0a0a0c');
      expect(lightTheme.components?.Button?.primaryColor).toBe('#ffffff');
    });

    it('lifts secondary/tertiary/quaternary above the previous low-contrast hexes', () => {
      const t = darkTheme.token!;
      expect(t.colorTextSecondary).not.toBe('#a1a1aa');
      expect(t.colorTextTertiary).not.toBe('#71717a');
      expect(t.colorTextQuaternary).not.toBe('#52525b');
    });
  });
  it.each([
    ['light', lightTheme, lightPalette],
    ['dark', darkTheme, darkPalette],
  ] as const)('pins the %s status tints instead of letting Ant Design derive them', (_n, cfg, p) => {
    const t = cfg.token!;
    expect(t.colorWarningBg).toBe(p.warningBg);
    expect(t.colorWarningBorder).toBe(p.warningBorder);
    expect(t.colorWarningText).toBe(p.warningText);
    expect(t.colorSuccessBg).toBe(p.successBg);
    expect(t.colorInfoBg).toBe(p.infoBg);
    expect(t.colorErrorBg).toBe(p.dangerBg);
    expect(t.colorErrorText).toBe(p.dangerText);
    expect(cfg.components?.Alert?.colorInfo).toBe(p.info);
    expect(cfg.components?.Tag?.colorWarning).toBe(p.warning);
  });

  it.each([
    ['light', lightTheme, lightPalette],
    ['dark', darkTheme, darkPalette],
  ] as const)('hovers %s buttons and links in the tuned accent shade (#1514)', (_n, cfg, p) => {
    expect(cfg.token?.colorPrimaryHover).toBe(p.accentHover);
    expect(cfg.token?.colorLinkHover).toBe(p.accentHover);
  });

  it.each([
    ['light', lightTheme, lightPalette],
    ['dark', darkTheme, darkPalette],
  ] as const)('keeps the label of %s danger buttons and badges readable (#1514)', (_n, cfg, p) => {
    expect(cfg.components?.Button?.dangerColor).toBe(p.accentFg);
    expect(cfg.components?.Badge?.colorTextLightSolid).toBe(p.accentFg);
    const { colorError, colorErrorHover } = theme.getDesignToken(cfg);
    for (const fill of [colorError, colorErrorHover]) {
      expect(contrast(p.accentFg, fill), fill).toBeGreaterThanOrEqual(4.5);
    }
  });

  it.each([
    ['light', lightTheme, lightPalette],
    ['dark', darkTheme, darkPalette],
  ] as const)('outlines the %s form controls, and nothing else, with the control border', (_n, cfg, p) => {
    for (const name of ['Input', 'InputNumber', 'Select', 'DatePicker', 'Checkbox', 'Radio'] as const) {
      expect(cfg.components?.[name]?.colorBorder, name).toBe(p.borderControl);
    }
    expect(cfg.token?.colorBorder).not.toBe(p.borderControl);
    expect(cfg.components?.Button?.colorBorder).toBeUndefined();
  });
});
