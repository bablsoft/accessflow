import type { ComponentProps } from 'react';
import { Checkbox } from 'antd';

type CheckboxGroupProps = ComponentProps<typeof Checkbox.Group> & { 'aria-required'?: unknown };

/**
 * `Checkbox.Group` for a required `Form.Item`, which passes `aria-required` to its control. The
 * group renders it on a `role="group"`, where ARIA does not allow it.
 */
export function CheckboxGroup({ 'aria-required': _required, ...props }: CheckboxGroupProps) {
  return <Checkbox.Group {...props} />;
}
