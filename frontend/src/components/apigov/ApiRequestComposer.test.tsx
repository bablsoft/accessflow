import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import type { ApiConnectorVariableSummary } from '@/types/api';
import { newComposition, type KeyValuePair } from '@/utils/apiRequestComposition';
import '@/i18n';
import { ApiRequestComposer } from './ApiRequestComposer';

const locked: ApiConnectorVariableSummary = {
  name: 'nonce',
  kind: 'UUID',
  overridable: false,
} as ApiConnectorVariableSummary;

function Harness({
  overrides,
  variables,
}: {
  overrides: KeyValuePair[];
  variables?: ApiConnectorVariableSummary[];
}) {
  const [value, setValue] = useState({ ...newComposition(), variableOverrides: overrides });
  return (
    <>
      <output data-testid="overrides">{JSON.stringify(value.variableOverrides)}</output>
      <ApiRequestComposer
        value={value}
        onChange={setValue}
        defaultHeaders={{}}
        onTooLarge={() => undefined}
        connectorVariables={variables}
      />
    </>
  );
}

describe('ApiRequestComposer — variable overrides', () => {
  const stored = [{ key: 'nonce', value: 'n-1' }];

  // A resubmitted call can carry one, and the server refuses the call until it is removed (#1458).
  it.each<[string, ApiConnectorVariableSummary[]]>([
    ['is no longer overridable', [locked]],
    ['no longer exists', []],
  ])('lets the user remove an override whose variable %s', (_name, variables) => {
    render(<Harness overrides={stored} variables={variables} />);
    fireEvent.click(screen.getByText('Variables'));
    expect(screen.getByDisplayValue('n-1')).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText('Remove'));
    expect(screen.getByTestId('overrides')).toHaveTextContent('[]');
  });

  it('offers no override input when no variable can be overridden', () => {
    render(<Harness overrides={[]} variables={[locked]} />);
    fireEvent.click(screen.getByText('Variables'));
    expect(screen.getByText("None of this connector's variables may be overridden per request.")).toBeInTheDocument();
    expect(screen.getByText(/nonce/)).toBeInTheDocument();
  });

  it.each<[string, KeyValuePair[], ApiConnectorVariableSummary[] | undefined]>([
    ['the connector has no variables', [], []],
    ['overrides do not apply here', stored, undefined],
  ])('has no Variables tab when %s', (_name, overrides, variables) => {
    render(<Harness overrides={overrides} variables={variables} />);
    expect(screen.queryByText('Variables')).toBeNull();
  });
});
