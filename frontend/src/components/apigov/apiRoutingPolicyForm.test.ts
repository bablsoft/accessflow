import { describe, expect, it } from 'vitest';
import i18n from '@/i18n';
import type { ApiRoutingPolicy } from '@/types/api';
import {
  CREATE_DEFAULTS,
  actionRequiresApprovals,
  conditionsSummary,
  toFormValues,
  toInput,
  type ApiRoutingPolicyFormValues,
} from './apiRoutingPolicyForm';

const t = i18n.t.bind(i18n);

const policy: ApiRoutingPolicy = {
  id: 'pol-1',
  connector_id: 'conn-1',
  name: 'Guard writes',
  conditions: {
    write: true,
    verbs: ['POST', 'DELETE'],
    operations: ['createInvoice'],
    min_risk_level: 'HIGH',
    budget_exhausted: false,
    min_budget_used_percent: 80,
  },
  unknown_condition_keys: [],
  action: 'REQUIRE_APPROVALS',
  required_approvals: 2,
  priority: 10,
  enabled: true,
  created_at: '2026-12-01T10:00:00Z',
  updated_at: '2026-12-01T10:00:00Z',
  version: 3,
};

/** What the backend actually sends for an unconstrained org-wide policy: nulls are omitted. */
const bare: ApiRoutingPolicy = {
  id: 'pol-2',
  name: 'Reject everything',
  conditions: { verbs: [], operations: [] },
  unknown_condition_keys: [],
  action: 'AUTO_REJECT',
  priority: 50,
  enabled: false,
  created_at: '2026-12-01T10:00:00Z',
  updated_at: '2026-12-01T10:00:00Z',
  version: 0,
};

describe('apiRoutingPolicyForm', () => {
  it('knows which actions need an approval count', () => {
    expect(actionRequiresApprovals('REQUIRE_APPROVALS')).toBe(true);
    expect(actionRequiresApprovals('ESCALATE')).toBe(true);
    expect(actionRequiresApprovals('AUTO_APPROVE')).toBe(false);
    expect(actionRequiresApprovals('AUTO_REJECT')).toBe(false);
  });

  it('maps a full policy onto the form', () => {
    expect(toFormValues(policy)).toEqual({
      name: 'Guard writes',
      scoped: true,
      action: 'REQUIRE_APPROVALS',
      required_approvals: 2,
      priority: 10,
      enabled: true,
      call_kind: 'write',
      verbs: ['POST', 'DELETE'],
      operations: ['createInvoice'],
      min_risk_level: 'HIGH',
      budget_state: 'available',
      min_budget_used_percent: 80,
    });
  });

  it('maps omitted fields to an org-wide, unconstrained form', () => {
    expect(toFormValues(bare)).toEqual({
      name: 'Reject everything',
      scoped: false,
      action: 'AUTO_REJECT',
      required_approvals: null,
      priority: 50,
      enabled: false,
      call_kind: null,
      verbs: [],
      operations: [],
      min_risk_level: null,
      budget_state: null,
      min_budget_used_percent: null,
    });
  });

  it('reads the other side of both boolean conditions', () => {
    const values = toFormValues({
      ...bare,
      conditions: { verbs: [], operations: [], write: false, budget_exhausted: true },
    });
    expect(values.call_kind).toBe('read');
    expect(values.budget_state).toBe('exhausted');
  });

  it('round-trips a policy through the form', () => {
    expect(toInput(toFormValues(policy), 'conn-1')).toEqual({
      connector_id: 'conn-1',
      name: 'Guard writes',
      conditions: policy.conditions,
      action: 'REQUIRE_APPROVALS',
      required_approvals: 2,
      priority: 10,
      enabled: true,
    });
  });

  it('sends a null connector when the scope switch is off and nulls for unset conditions', () => {
    expect(toInput({ ...CREATE_DEFAULTS, name: '  All calls ', scoped: false }, 'conn-1')).toEqual({
      connector_id: null,
      name: 'All calls',
      conditions: {
        write: null,
        verbs: [],
        operations: [],
        min_risk_level: null,
        budget_exhausted: null,
        min_budget_used_percent: null,
      },
      action: 'REQUIRE_APPROVALS',
      required_approvals: 1,
      priority: 100,
      enabled: true,
    });
  });

  it('drops the approval count for the auto actions and blank operations', () => {
    const values: ApiRoutingPolicyFormValues = {
      ...CREATE_DEFAULTS,
      name: 'x',
      action: 'AUTO_APPROVE',
      required_approvals: 3,
      call_kind: 'read',
      budget_state: 'exhausted',
      operations: [' listPets ', '  '],
      verbs: [' mutation ', ''],
    };

    const input = toInput(values, 'conn-1');

    expect(input.required_approvals).toBeNull();
    expect(input.conditions.operations).toEqual(['listPets']);
    expect(input.conditions.verbs).toEqual(['mutation']);
    expect(input.conditions.write).toBe(false);
    expect(input.conditions.budget_exhausted).toBe(true);
  });

  it('tolerates a form that never rendered its optional fields', () => {
    const input = toInput(
      { name: 'x', scoped: true, action: 'ESCALATE', priority: 1, enabled: true },
      'conn-1',
    );

    expect(input.required_approvals).toBeNull();
    expect(input.conditions.verbs).toEqual([]);
    expect(input.conditions.operations).toEqual([]);
  });

  it('summarises every condition in order', () => {
    expect(conditionsSummary(t, policy.conditions)).toBe(
      'write calls · POST, DELETE · operations createInvoice · risk ≥ High · budget not used up · budget ≥ 80%',
    );
  });

  it('summarises the read and budget-used-up variants', () => {
    expect(
      conditionsSummary(t, { verbs: [], operations: [], write: false, budget_exhausted: true }),
    ).toBe('read calls · budget used up');
  });

  it('says so when a policy matches every call', () => {
    expect(conditionsSummary(t, bare.conditions)).toBe('Matches every call');
  });
});
