import type { TFunction } from 'i18next';
import type {
  ApiRoutingConditions,
  ApiRoutingConditionsInput,
  ApiRoutingPolicy,
  ApiRoutingPolicyInput,
  RiskLevel,
  RoutingAction,
} from '@/types/api';
import { riskLevelLabel } from '@/utils/enumLabels';

/** A three-way choice for the two boolean conditions: unset means the condition is not applied. */
export type CallKind = 'write' | 'read';
export type BudgetState = 'exhausted' | 'available';

export const MAX_OPERATIONS = 100;
export const MAX_OPERATION_LENGTH = 255;
export const MAX_VERBS = 50;
export const MAX_VERB_LENGTH = 255;

/** Form model of the API routing-policy modal; the six conditions map 1:1 onto the wire shape. */
export interface ApiRoutingPolicyFormValues {
  name: string;
  scoped: boolean;
  action: RoutingAction;
  required_approvals?: number | null;
  priority: number;
  enabled: boolean;
  call_kind?: CallKind | null;
  verbs?: string[];
  operations?: string[];
  min_risk_level?: RiskLevel | null;
  budget_state?: BudgetState | null;
  min_budget_used_percent?: number | null;
}

/** REQUIRE_APPROVALS and ESCALATE need a count; the backend stores null for the auto actions. */
export const actionRequiresApprovals = (action: RoutingAction): boolean =>
  action === 'REQUIRE_APPROVALS' || action === 'ESCALATE';

export const CREATE_DEFAULTS: ApiRoutingPolicyFormValues = {
  name: '',
  scoped: true,
  action: 'REQUIRE_APPROVALS',
  required_approvals: 1,
  priority: 100,
  enabled: true,
  call_kind: null,
  verbs: [],
  operations: [],
  min_risk_level: null,
  budget_state: null,
  min_budget_used_percent: null,
};

export function toFormValues(policy: ApiRoutingPolicy): ApiRoutingPolicyFormValues {
  const c = policy.conditions;
  return {
    name: policy.name,
    scoped: policy.connector_id != null,
    action: policy.action,
    required_approvals: policy.required_approvals ?? null,
    priority: policy.priority,
    enabled: policy.enabled,
    call_kind: c.write == null ? null : c.write ? 'write' : 'read',
    verbs: [...c.verbs],
    operations: [...c.operations],
    min_risk_level: c.min_risk_level ?? null,
    budget_state: c.budget_exhausted == null ? null : c.budget_exhausted ? 'exhausted' : 'available',
    min_budget_used_percent: c.min_budget_used_percent ?? null,
  };
}

function toConditions(values: ApiRoutingPolicyFormValues): ApiRoutingConditionsInput {
  return {
    write: values.call_kind == null ? null : values.call_kind === 'write',
    verbs: (values.verbs ?? []).map((v) => v.trim()).filter((v) => v.length > 0),
    operations: (values.operations ?? []).map((o) => o.trim()).filter((o) => o.length > 0),
    min_risk_level: values.min_risk_level ?? null,
    budget_exhausted: values.budget_state == null ? null : values.budget_state === 'exhausted',
    min_budget_used_percent: values.min_budget_used_percent ?? null,
  };
}

export function toInput(values: ApiRoutingPolicyFormValues, connectorId: string): ApiRoutingPolicyInput {
  return {
    connector_id: values.scoped ? connectorId : null,
    name: values.name.trim(),
    conditions: toConditions(values),
    action: values.action,
    required_approvals: actionRequiresApprovals(values.action)
      ? (values.required_approvals ?? null)
      : null,
    priority: values.priority,
    enabled: values.enabled,
  };
}

/** Compact one-line summary of a policy's conditions for the table. */
export function conditionsSummary(t: TFunction, conditions: ApiRoutingConditions): string {
  const parts: string[] = [];
  if (conditions.write != null) {
    parts.push(
      conditions.write ? t('apiGov.routingPolicies.summaryWrite') : t('apiGov.routingPolicies.summaryRead'),
    );
  }
  if (conditions.verbs.length > 0) {
    parts.push(conditions.verbs.join(', '));
  }
  if (conditions.operations.length > 0) {
    parts.push(
      t('apiGov.routingPolicies.summaryOperations', { operations: conditions.operations.join(', ') }),
    );
  }
  if (conditions.min_risk_level != null) {
    parts.push(
      t('apiGov.routingPolicies.summaryMinRisk', { risk: riskLevelLabel(t, conditions.min_risk_level) }),
    );
  }
  if (conditions.budget_exhausted != null) {
    parts.push(
      conditions.budget_exhausted
        ? t('apiGov.routingPolicies.summaryBudgetExhausted')
        : t('apiGov.routingPolicies.summaryBudgetAvailable'),
    );
  }
  if (conditions.min_budget_used_percent != null) {
    parts.push(
      t('apiGov.routingPolicies.summaryBudgetPercent', { percent: conditions.min_budget_used_percent }),
    );
  }
  return parts.length > 0 ? parts.join(' · ') : t('apiGov.routingPolicies.summaryMatchAll');
}
