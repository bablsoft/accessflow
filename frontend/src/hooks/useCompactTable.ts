import { Grid } from 'antd';

/**
 * True where Ant Design drops the columns with `responsive: ['md']`. The columns that stay then
 * give up their fixed widths and take over what the dropped ones said. Pass `scroll={{ x: true }}`:
 * cells wrap to fit, and only what cannot wrap scrolls inside the table instead of the page.
 */
export function useCompactTable(): boolean {
  return Grid.useBreakpoint().md === false;
}
