import { theme, type ThemeConfig } from 'antd';
import { DURATION_MS, darkPalette, lightPalette, type Palette } from './palette';

const fontFamily =
  "'Geist Variable', 'Geist', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif";
const fontFamilyCode =
  "'Geist Mono Variable', 'Geist Mono', 'SF Mono', Menlo, Consolas, monospace";

const seconds = (ms: number) => `${ms / 1000}s`;

const sharedToken = {
  fontFamily,
  fontFamilyCode,
  fontSize: 13,
  borderRadius: 6,
  borderRadiusSM: 4,
  borderRadiusLG: 8,
  controlHeight: 32,
  controlHeightSM: 26,
  motionDurationFast: seconds(DURATION_MS.fast),
  motionDurationMid: seconds(DURATION_MS.base),
  motionDurationSlow: seconds(DURATION_MS.slow),
  motionEaseOut: 'cubic-bezier(0.16, 1, 0.3, 1)',
  motionEaseInOut: 'cubic-bezier(0.65, 0, 0.35, 1)',
};

// The dark algorithm dims seed colours; component-level overrides skip the algorithm, so status
// surfaces get the palette's exact icon colours.
const statusColors = (p: Palette) => ({
  colorInfo: p.info,
  colorSuccess: p.success,
  colorWarning: p.warning,
  colorError: p.danger,
});

// Only what the user types into, picks from or ticks: the global `colorBorder` also draws cards,
// dividers and tables, which need no such contrast.
const controlBorders = (p: Palette) => {
  const border = { colorBorder: p.borderControl };
  return {
    Input: border,
    InputNumber: border,
    Select: border,
    DatePicker: border,
    Checkbox: border,
    Radio: border,
  };
};

function buildTheme(p: Palette, dark: boolean): ThemeConfig {
  return {
    algorithm: dark ? theme.darkAlgorithm : theme.defaultAlgorithm,
    cssVar: { key: 'af' },
    hashed: false,
    token: {
      ...sharedToken,
      colorPrimary: p.accent,
      // Ant Design's own light hover shades fall below 4.5:1, as text and under a white label.
      colorPrimaryHover: p.accentHover,
      colorLinkHover: p.accentHover,
      ...(dark ? {} : { colorErrorHover: p.dangerText }),
      colorInfo: p.info,
      colorSuccess: p.success,
      colorWarning: p.warning,
      colorError: p.danger,
      // Ant Design derives these tints from the seeds above; ours are tuned, so set them outright.
      colorInfoBg: p.infoBg,
      colorInfoBgHover: p.infoBg,
      colorInfoBorder: p.infoBorder,
      colorInfoBorderHover: p.infoBorder,
      colorInfoText: p.infoText,
      colorSuccessBg: p.successBg,
      colorSuccessBgHover: p.successBg,
      colorSuccessBorder: p.successBorder,
      colorSuccessBorderHover: p.successBorder,
      colorSuccessText: p.successText,
      colorWarningBg: p.warningBg,
      colorWarningBgHover: p.warningBg,
      colorWarningBorder: p.warningBorder,
      colorWarningBorderHover: p.warningBorder,
      colorWarningText: p.warningText,
      colorErrorBg: p.dangerBg,
      colorErrorBgHover: p.dangerBg,
      colorErrorBorder: p.dangerBorder,
      colorErrorBorderHover: p.dangerBorder,
      colorErrorText: p.dangerText,
      colorLink: p.accent,
      colorBgBase: p.bg,
      colorBgContainer: p.bgElev,
      colorBgElevated: p.bgElev,
      colorBgLayout: p.bg,
      colorBorder: p.border,
      colorBorderSecondary: dark ? p.bgHover : p.bgActive,
      colorText: p.fg,
      colorTextSecondary: p.fgMuted,
      colorTextTertiary: p.fgSubtle,
      colorTextQuaternary: p.fgFaint,
      colorTextPlaceholder: p.fgFaint,
    },
    components: {
      ...controlBorders(p),
      Layout: {
        bodyBg: p.bg,
        headerBg: p.bgElev,
        siderBg: p.bgSidebar,
      },
      Menu: {
        itemBg: 'transparent',
        itemSelectedBg: p.bgActive,
        itemHoverBg: p.bgHover,
        itemSelectedColor: p.fg,
        itemColor: p.fgMuted,
      },
      Table: {
        headerBg: p.bgHover,
        headerColor: p.fgMuted,
        headerSplitColor: dark ? p.border : p.bgActive,
        rowHoverBg: p.bgSubtle,
        borderColor: dark ? p.border : p.bgActive,
        headerBorderRadius: 8,
        cellPaddingBlock: 12,
        cellPaddingInline: 14,
      },
      Button: {
        fontWeight: 500,
        // The dark accent is a light cobalt; Ant Design's default white label fails AA on it, and on the
        // dark danger fill.
        primaryColor: p.accentFg,
        dangerColor: p.accentFg,
        primaryShadow: 'none',
        defaultShadow: 'none',
        dangerShadow: 'none',
      },
      // The count, on the same danger fill.
      Badge: { colorTextLightSolid: p.accentFg },
      Card: {
        headerFontSize: 14,
        headerBg: 'transparent',
      },
      Modal: {
        borderRadiusLG: 12,
        titleFontSize: 16,
      },
      Tabs: {
        titleFontSize: 13,
        horizontalItemGutter: 24,
      },
      Tooltip: {
        colorBgSpotlight: dark ? p.bgActive : p.fg,
      },
      Segmented: {
        trackBg: p.bgHover,
      },
      Tag: {
        ...statusColors(p),
        defaultBg: p.bgHover,
      },
      Alert: statusColors(p),
      Message: statusColors(p),
      Notification: statusColors(p),
    },
  };
}

export const lightTheme: ThemeConfig = buildTheme(lightPalette, false);
export const darkTheme: ThemeConfig = buildTheme(darkPalette, true);
