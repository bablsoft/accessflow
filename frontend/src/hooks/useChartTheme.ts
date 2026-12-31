import { usePreferencesStore } from '@/store/preferencesStore';

/** The `theme` prop for an `@ant-design/charts` chart, which does not follow the app theme by itself. */
export function useChartTheme(): 'light' | 'dark' {
  return usePreferencesStore((s) => s.theme);
}
