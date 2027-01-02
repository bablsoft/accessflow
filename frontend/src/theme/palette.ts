// The colours Ant Design needs as literal values (its algorithms derive ramps from them, so a
// `var(--…)` reference is not enough). `src/styles/tokens.css` carries the same values for plain
// CSS; `tokenParity.test.ts` fails the build when the two disagree.

export interface Palette {
  bg: string;
  bgElev: string;
  bgSubtle: string;
  bgHover: string;
  bgActive: string;
  bgSidebar: string;
  border: string;
  borderStrong: string;
  borderControl: string;
  fg: string;
  fgMuted: string;
  fgSubtle: string;
  fgFaint: string;
  accent: string;
  accentHover: string;
  accentFg: string;
  info: string;
  success: string;
  warning: string;
  danger: string;
  infoBg: string;
  infoBorder: string;
  infoText: string;
  successBg: string;
  successBorder: string;
  successText: string;
  warningBg: string;
  warningBorder: string;
  warningText: string;
  dangerBg: string;
  dangerBorder: string;
  dangerText: string;
}

/** The CSS custom property in `tokens.css` that mirrors each palette entry. */
export const PALETTE_CSS_VARS: Record<keyof Palette, string> = {
  bg: '--bg',
  bgElev: '--bg-elev',
  bgSubtle: '--bg-subtle',
  bgHover: '--bg-hover',
  bgActive: '--bg-active',
  bgSidebar: '--bg-sidebar',
  border: '--border',
  borderStrong: '--border-strong',
  borderControl: '--border-control',
  fg: '--fg',
  fgMuted: '--fg-muted',
  fgSubtle: '--fg-subtle',
  fgFaint: '--fg-faint',
  accent: '--accent',
  accentHover: '--accent-hover',
  accentFg: '--accent-fg',
  info: '--status-info',
  success: '--risk-low',
  warning: '--status-warn',
  danger: '--risk-crit',
  infoBg: '--status-info-bg',
  infoBorder: '--status-info-border',
  infoText: '--status-info-text',
  successBg: '--risk-low-bg',
  successBorder: '--risk-low-border',
  successText: '--risk-low-text',
  warningBg: '--status-warn-bg',
  warningBorder: '--status-warn-border',
  warningText: '--status-warn-text',
  dangerBg: '--risk-crit-bg',
  dangerBorder: '--risk-crit-border',
  dangerText: '--risk-crit-text',
};

export const lightPalette: Palette = {
  bg: '#fafafa',
  bgElev: '#ffffff',
  bgSubtle: '#f9f9fb',
  bgHover: '#f4f4f5',
  bgActive: '#ececef',
  bgSidebar: '#ffffff',
  border: '#e7e7ea',
  borderStrong: '#d4d4d8',
  borderControl: '#8b8b94',
  fg: '#18181b',
  fgMuted: '#52525b',
  fgSubtle: '#5f5f69',
  fgFaint: '#696972',
  accent: '#255ce8',
  accentHover: '#174bd7',
  accentFg: '#ffffff',
  info: '#255ce8',
  success: '#147a3a',
  warning: '#a94e08',
  danger: '#b91c1c',
  infoBg: '#f0f5ff',
  infoBorder: '#c7dbff',
  infoText: '#1e3a8a',
  successBg: '#f0fdf4',
  successBorder: '#bbf7d0',
  successText: '#14532d',
  warningBg: '#fffbeb',
  warningBorder: '#fde68a',
  warningText: '#78350f',
  dangerBg: '#fef2f2',
  dangerBorder: '#fecaca',
  dangerText: '#7f1d1d',
};

export const darkPalette: Palette = {
  bg: '#09090b',
  bgElev: '#131316',
  bgSubtle: '#1a1a1f',
  bgHover: '#1c1c20',
  bgActive: '#232328',
  bgSidebar: '#0c0c0e',
  border: '#232328',
  borderStrong: '#2e2e35',
  borderControl: '#66666f',
  fg: '#fafafa',
  fgMuted: '#d4d4d8',
  fgSubtle: '#a1a1aa',
  fgFaint: '#8b8b94',
  accent: '#74acff',
  accentHover: '#9cc6ff',
  accentFg: '#0a0a0c',
  info: '#74acff',
  success: '#4ade80',
  warning: '#fbbf24',
  danger: '#f87171',
  infoBg: '#0f1a30',
  infoBorder: '#22407a',
  infoText: '#cfe0ff',
  successBg: '#0d1f15',
  successBorder: '#1d4a2e',
  successText: '#bbf7d0',
  warningBg: '#1f180a',
  warningBorder: '#5a4214',
  warningText: '#fde68a',
  dangerBg: '#230f10',
  dangerBorder: '#5c2426',
  dangerText: '#fecaca',
};

/** Durations shared by CSS (`--dur-*`), Ant Design's motion tokens and the Motion presets. */
export const DURATION_MS = { fast: 120, base: 180, slow: 260 } as const;

export const EASE_OUT = [0.16, 1, 0.3, 1] as const;
export const EASE_IN = [0.7, 0, 0.84, 0] as const;
