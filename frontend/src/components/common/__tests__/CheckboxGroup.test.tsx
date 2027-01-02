import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { CheckboxGroup } from '../CheckboxGroup';

function Values() {
  const values = Form.useWatch('triggers') as string[] | undefined;
  return <output>{(values ?? []).join(',')}</output>;
}

describe('CheckboxGroup', () => {
  it('works in a required field without putting aria-required on the group (#1514)', async () => {
    render(
      <Form>
        <Form.Item name="triggers" label="Triggers" rules={[{ required: true }]}>
          <CheckboxGroup options={['one', 'two']} />
        </Form.Item>
        <Values />
      </Form>,
    );
    const group = screen.getByRole('group');
    expect(group).not.toHaveAttribute('aria-required');
    expect(group).toHaveAttribute('id', 'triggers');
    fireEvent.click(screen.getByLabelText('two'));
    expect(await screen.findByText('two', { selector: 'output' })).toBeInTheDocument();
  });
});
