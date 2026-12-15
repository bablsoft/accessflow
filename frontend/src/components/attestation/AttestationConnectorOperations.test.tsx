import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import type { AttestationItem } from '@/types/api';
import { AttestationConnectorOperations } from './AttestationConnectorOperations';
import { AttestationResourceCell } from './AttestationResourceCell';

function item(overrides: Partial<AttestationItem> = {}): AttestationItem {
  return {
    id: 'item-1',
    campaign_id: 'camp-1',
    permission_id: 'perm-1',
    datasource_id: null,
    datasource_name: null,
    connector_id: 'conn-1',
    connector_name: 'Billing API',
    subject_user_id: 'u-1',
    subject_user_email: 'analyst@example.com',
    subject_user_display_name: 'Analyst One',
    can_read: true,
    can_write: false,
    can_ddl: false,
    can_break_glass: false,
    can_override_variables: false,
    allowed_operations: [],
    removed_operations: [],
    permission_expires_at: null,
    permission_created_at: '2026-06-01T00:00:00Z',
    row_limit_override: null,
    effective_row_limit: null,
    row_limit_source: null,
    usage_last_used_at: null,
    usage_count: null,
    usage_granted_target_count: null,
    usage_used_target_count: null,
    usage_recommendation: null,
    decision: 'PENDING',
    close_reason: null,
    decided_by: null,
    decided_at: null,
    decision_comment: null,
    created_at: '2026-06-20T00:00:00Z',
    ...overrides,
  };
}

describe('AttestationConnectorOperations', () => {
  it('renders nothing for a datasource item', () => {
    const { container } = render(
      <AttestationConnectorOperations
        item={item({ connector_id: null, connector_name: null, datasource_id: 'ds-1' })}
      />,
    );
    expect(container).toBeEmptyDOMElement();
  });

  it('says every operation is allowed for an empty allow-list and shows no badge', () => {
    render(<AttestationConnectorOperations item={item()} />);
    expect(screen.getByText('All operations')).toBeInTheDocument();
    expect(screen.queryByTestId('attestation-removed-operations')).not.toBeInTheDocument();
  });

  it('counts the allowed operations and badges the removed ones with their ids', async () => {
    render(
      <AttestationConnectorOperations
        item={item({
          allowed_operations: ['getInvoice', 'legacyExport', 'oldPing'],
          removed_operations: ['legacyExport', 'oldPing'],
        })}
      />,
    );
    expect(screen.getByTestId('attestation-allowed-operations')).toHaveTextContent('3 operations');
    const badge = screen.getByTestId('attestation-removed-operations');
    expect(badge).toHaveTextContent('2 removed operations');
    fireEvent.mouseEnter(badge);
    expect(await screen.findByText(/legacyExport, oldPing/)).toBeInTheDocument();
  });
});

describe('AttestationResourceCell', () => {
  it('names the connector and tags it as an API', () => {
    render(<AttestationResourceCell item={item()} />);
    expect(screen.getByText('Billing API')).toBeInTheDocument();
    expect(screen.getByText('API')).toBeInTheDocument();
  });

  it('falls back to the connector id when the name is missing', () => {
    render(<AttestationResourceCell item={item({ connector_name: null })} />);
    expect(screen.getByText('conn-1')).toBeInTheDocument();
  });

  it('names the datasource for a datasource item, or a dash when it is unknown', () => {
    const { rerender } = render(
      <AttestationResourceCell
        item={item({ connector_id: null, connector_name: null, datasource_name: 'Prod' })}
      />,
    );
    expect(screen.getByText('Prod')).toBeInTheDocument();
    rerender(
      <AttestationResourceCell
        item={item({ connector_id: null, connector_name: null, datasource_name: null })}
      />,
    );
    expect(screen.getByText('—')).toBeInTheDocument();
  });
});
