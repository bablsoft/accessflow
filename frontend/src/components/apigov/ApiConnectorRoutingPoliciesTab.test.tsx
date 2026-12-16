import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import type { ApiRoutingPolicy } from '@/types/api';

const {
  listApiRoutingPolicies,
  createApiRoutingPolicy,
  updateApiRoutingPolicy,
  deleteApiRoutingPolicy,
  listApiOperations,
} = vi.hoisted(() => ({
  listApiRoutingPolicies: vi.fn(),
  createApiRoutingPolicy: vi.fn(),
  updateApiRoutingPolicy: vi.fn(),
  deleteApiRoutingPolicy: vi.fn(),
  listApiOperations: vi.fn(),
}));

vi.mock('@/api/apiRoutingPolicies', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiRoutingPolicies')>(
    '@/api/apiRoutingPolicies',
  );
  return {
    ...actual,
    listApiRoutingPolicies,
    createApiRoutingPolicy,
    updateApiRoutingPolicy,
    deleteApiRoutingPolicy,
  };
});

vi.mock('@/api/apiConnectors', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiConnectors')>('@/api/apiConnectors');
  return { ...actual, listApiOperations };
});

const { ApiConnectorRoutingPoliciesTab } = await import('./ApiConnectorRoutingPoliciesTab');

const scopedPolicy: ApiRoutingPolicy = {
  id: 'pol-1',
  connector_id: 'conn-1',
  name: 'Guard risky writes',
  conditions: { write: true, verbs: ['POST'], operations: [], min_risk_level: 'HIGH' },
  unknown_condition_keys: [],
  action: 'REQUIRE_APPROVALS',
  required_approvals: 2,
  priority: 10,
  enabled: true,
  created_at: '2026-12-01T10:00:00Z',
  updated_at: '2026-12-01T10:00:00Z',
  version: 4,
};

const globalPolicy: ApiRoutingPolicy = {
  id: 'pol-2',
  name: 'Stop on budget',
  conditions: { verbs: [], operations: [], budget_exhausted: true },
  unknown_condition_keys: [],
  action: 'AUTO_REJECT',
  priority: 50,
  enabled: false,
  created_at: '2026-12-01T10:00:00Z',
  updated_at: '2026-12-01T10:00:00Z',
  version: 0,
};

const seededPolicy: ApiRoutingPolicy = {
  id: 'pol-3',
  connector_id: 'conn-1',
  name: 'Hand seeded',
  conditions: { verbs: [], operations: [] },
  unknown_condition_keys: ['wirte'],
  action: 'AUTO_APPROVE',
  priority: 70,
  enabled: true,
  created_at: '2026-12-01T10:00:00Z',
  updated_at: '2026-12-01T10:00:00Z',
  version: 1,
};

function wrap(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return (
    <QueryClientProvider client={client}>
      <AntdApp>{node}</AntdApp>
    </QueryClientProvider>
  );
}

const onOpenSimulate = vi.fn();

function renderTab() {
  return render(
    wrap(<ApiConnectorRoutingPoliciesTab connectorId="conn-1" onOpenSimulate={onOpenSimulate} />),
  );
}

async function pickOption(combobox: HTMLElement, label: string) {
  fireEvent.mouseDown(combobox);
  await waitFor(() =>
    expect(
      [...document.querySelectorAll('.ant-select-item-option-content')].some(
        (o) => o.textContent === label,
      ),
    ).toBe(true),
  );
  const option = [...document.querySelectorAll('.ant-select-item-option-content')].find(
    (o) => o.textContent === label,
  );
  fireEvent.click(option!);
}

describe('ApiConnectorRoutingPoliciesTab', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    listApiRoutingPolicies.mockResolvedValue([scopedPolicy, globalPolicy, seededPolicy]);
    listApiOperations.mockResolvedValue([
      { operation_id: 'createInvoice', verb: 'POST', path: '/invoices', summary: null, write: true },
    ]);
    createApiRoutingPolicy.mockResolvedValue(scopedPolicy);
    updateApiRoutingPolicy.mockResolvedValue(scopedPolicy);
    deleteApiRoutingPolicy.mockResolvedValue(undefined);
  });

  it('lists the policies for the connector with scope, action, state and conditions', async () => {
    renderTab();

    await screen.findByText('Guard risky writes');
    expect(listApiRoutingPolicies.mock.calls[0]![0]).toBe('conn-1');
    expect(screen.getByText('Stop on budget')).toBeInTheDocument();
    // Only the policy with no connector carries the Global tag.
    expect(screen.getAllByText('Global')).toHaveLength(1);
    expect(screen.getByText('Require approvals')).toBeInTheDocument();
    expect(screen.getByText('×2')).toBeInTheDocument();
    expect(screen.getByText('Auto-reject')).toBeInTheDocument();
    expect(screen.getByText('write calls · POST · risk ≥ High')).toBeInTheDocument();
    expect(screen.getByText('budget used up')).toBeInTheDocument();
    expect(screen.getByText('Matches every call')).toBeInTheDocument();
    expect(screen.getAllByText('Disabled')).toHaveLength(1);
    // A hand-seeded row with keys routing ignores is flagged in the list.
    expect(screen.getAllByText('Unreadable conditions')).toHaveLength(1);
  });

  it('shows the empty state when there are no policies', async () => {
    listApiRoutingPolicies.mockResolvedValue([]);
    renderTab();

    expect(await screen.findByText('No routing policies')).toBeInTheDocument();
  });

  it('jumps to the Simulate tab from the hint', async () => {
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getByRole('button', { name: 'Check a policy on the Simulate tab' }));

    expect(onOpenSimulate).toHaveBeenCalledTimes(1);
  });

  it('creates a connector-scoped AUTO_REJECT policy with no approval count', async () => {
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getByRole('button', { name: /add policy/i }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Name'), { target: { value: 'Stop spend' } });

    // The default action needs an approval count; an auto action hides the field.
    expect(within(dialog).getByLabelText('Required approvals')).toBeInTheDocument();
    await pickOption(within(dialog).getByRole('combobox', { name: 'Action' }), 'Auto-reject');
    await waitFor(() =>
      expect(within(dialog).queryByLabelText('Required approvals')).not.toBeInTheDocument(),
    );
    await pickOption(within(dialog).getByRole('combobox', { name: 'Monthly budget' }), 'Used up');

    fireEvent.click(screen.getByRole('button', { name: 'Create policy' }));

    await waitFor(() => expect(createApiRoutingPolicy).toHaveBeenCalledTimes(1));
    expect(createApiRoutingPolicy.mock.calls[0]![0]).toEqual({
      connector_id: 'conn-1',
      name: 'Stop spend',
      action: 'AUTO_REJECT',
      required_approvals: null,
      priority: 100,
      enabled: true,
      conditions: {
        write: null,
        verbs: [],
        operations: [],
        min_risk_level: null,
        budget_exhausted: true,
        min_budget_used_percent: null,
      },
    });
    expect(await screen.findByText('Policy created')).toBeInTheDocument();
  });

  it('refuses to submit without a name', async () => {
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getByRole('button', { name: /add policy/i }));
    await screen.findByRole('dialog');
    fireEvent.click(screen.getByRole('button', { name: 'Create policy' }));

    await waitFor(() =>
      expect(document.querySelector('.ant-form-item-explain-error')).toBeInTheDocument(),
    );
    expect(createApiRoutingPolicy).not.toHaveBeenCalled();
  });

  it('refuses more than 100 operations', async () => {
    listApiRoutingPolicies.mockResolvedValue([
      {
        ...scopedPolicy,
        conditions: { verbs: [], operations: Array.from({ length: 101 }, (_v, i) => `op${i}`) },
      },
    ]);
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    await screen.findByRole('dialog');
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));

    expect(await screen.findByText('A policy can name at most 100 operations')).toBeInTheDocument();
    expect(updateApiRoutingPolicy).not.toHaveBeenCalled();
  });

  it('refuses more than 50 verbs', async () => {
    listApiRoutingPolicies.mockResolvedValue([
      {
        ...scopedPolicy,
        conditions: {
          verbs: [...Array.from({ length: 50 }, (_v, i) => `verb${i}`), 'v'.repeat(256)],
          operations: [],
        },
      },
    ]);
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    await screen.findByRole('dialog');
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));

    expect(await screen.findByText('A policy can name at most 50 verbs')).toBeInTheDocument();
    expect(updateApiRoutingPolicy).not.toHaveBeenCalled();
  });

  it('refuses a verb over 255 characters', async () => {
    listApiRoutingPolicies.mockResolvedValue([
      { ...scopedPolicy, conditions: { verbs: ['v'.repeat(256)], operations: [] } },
    ]);
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    await screen.findByRole('dialog');
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));

    expect(await screen.findByText('A verb can be at most 255 characters')).toBeInTheDocument();
    expect(updateApiRoutingPolicy).not.toHaveBeenCalled();
  });

  it('refuses an operation id over 255 characters', async () => {
    listApiRoutingPolicies.mockResolvedValue([
      { ...scopedPolicy, conditions: { verbs: [], operations: ['x'.repeat(256)] } },
    ]);
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    await screen.findByRole('dialog');
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));

    expect(
      await screen.findByText('An operation id can be at most 255 characters'),
    ).toBeInTheDocument();
    expect(updateApiRoutingPolicy).not.toHaveBeenCalled();
  });

  it('prefills the edit modal and sends the version with an org-wide scope', async () => {
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0]!);
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText('Name')).toHaveValue('Guard risky writes'));
    expect(within(dialog).getByLabelText('Required approvals')).toHaveValue('2');

    // The scope switch is first and starts on for a connector-scoped policy.
    const scope = within(dialog).getAllByRole('switch')[0]!;
    expect(scope.getAttribute('aria-checked')).toBe('true');
    fireEvent.click(scope);
    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));

    await waitFor(() => expect(updateApiRoutingPolicy).toHaveBeenCalledTimes(1));
    const [policyId, input] = updateApiRoutingPolicy.mock.calls[0]!;
    expect(policyId).toBe('pol-1');
    expect(input).toEqual(
      expect.objectContaining({
        connector_id: null,
        name: 'Guard risky writes',
        action: 'REQUIRE_APPROVALS',
        required_approvals: 2,
        version: 4,
      }),
    );
    expect(input.conditions).toEqual(
      expect.objectContaining({ write: true, verbs: ['POST'], min_risk_level: 'HIGH' }),
    );
    expect(createApiRoutingPolicy).not.toHaveBeenCalled();
    expect(await screen.findByText('Policy updated')).toBeInTheDocument();
  });

  it('warns when the edited policy has conditions routing ignores', async () => {
    renderTab();
    await screen.findByText('Hand seeded');

    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[2]!);
    const dialog = await screen.findByRole('dialog');

    expect(
      within(dialog).getByText('This policy has conditions that routing ignores'),
    ).toBeInTheDocument();
    expect(within(dialog).getByText(/not understood: wirte\./)).toBeInTheDocument();
  });

  it('shows the server detail and refetches when a save is refused', async () => {
    updateApiRoutingPolicy.mockRejectedValue({
      isAxiosError: true,
      response: {
        status: 409,
        data: {
          error: 'API_ROUTING_POLICY_CONCURRENT_UPDATE',
          detail: 'This routing policy was changed by someone else. Reload it and try again.',
        },
      },
    });
    renderTab();
    await screen.findByText('Guard risky writes');
    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0]!);
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText('Name')).toHaveValue('Guard risky writes'));

    fireEvent.click(screen.getByRole('button', { name: 'Save policy' }));

    expect(
      await screen.findByText('This routing policy was changed by someone else. Reload it and try again.'),
    ).toBeInTheDocument();
    await waitFor(() => expect(listApiRoutingPolicies).toHaveBeenCalledTimes(2));
    // The modal stays open so the admin's edits are not lost.
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('deletes a policy after confirming the Popconfirm', async () => {
    renderTab();
    await screen.findByText('Guard risky writes');

    fireEvent.click(screen.getAllByRole('button', { name: 'Delete' })[0]!);
    await screen.findByText('Delete this policy?');
    const allDeletes = screen.getAllByRole('button', { name: 'Delete' });
    fireEvent.click(allDeletes[allDeletes.length - 1]!);

    await waitFor(() => expect(deleteApiRoutingPolicy).toHaveBeenCalledTimes(1));
    expect(deleteApiRoutingPolicy.mock.calls[0]![0]).toBe('pol-1');
    expect(await screen.findByText('Policy deleted')).toBeInTheDocument();
  });
});
