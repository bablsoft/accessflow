import { describe, expect, it } from 'vitest';
import type { TFunction } from 'i18next';
import i18n from '@/i18n';
import en from '@/locales/en.json';
import {
  KNOWN_DETAIL_KEYS,
  detailLabel,
  extractRoutingPolicies,
  formatStepDetails,
} from './decisionTraceDetails';

const t = i18n.t.bind(i18n) as unknown as TFunction;

describe('detailLabel', () => {
  it.each(KNOWN_DETAIL_KEYS)('has an English label for %s', (key) => {
    expect((en.decisionTrace.detail as Record<string, string>)[key]).toBeTruthy();
    expect(detailLabel(key, t)).not.toBe(`decisionTrace.detail.${key}`);
  });

  it('humanises a key the backend adds later instead of dropping it', () => {
    expect(detailLabel('brand_new_signal', t)).toBe('Brand new signal');
  });
});

describe('formatStepDetails', () => {
  it('returns no rows for an empty details object', () => {
    expect(formatStepDetails({}, t)).toEqual([]);
  });

  it('keeps the backend insertion order and formats scalars', () => {
    const rows = formatStepDetails(
      { query_type: 'UPDATE', has_where_clause: false, limit: 5, extra_thing: 'x' },
      t,
    );
    expect(rows.map((r) => r.key)).toEqual(['query_type', 'has_where_clause', 'limit', 'extra_thing']);
    expect(rows[0]?.value).toBe('Update');
    expect(rows[1]?.value).toBe('No');
    expect(rows[2]?.value).toBe('5');
    expect(rows[3]?.label).toBe('Extra thing');
  });

  it('labels the review plan AI keys and localises the AI outcome', () => {
    const rows = formatStepDetails({ requires_ai_review: true, ai_outcome: 'SKIPPED' }, t);
    expect(rows[0]?.label).toBe('Requires AI review');
    expect(rows[0]?.value).toBe('Yes');
    expect(rows[1]?.label).toBe('AI outcome');
    expect(rows[1]?.value).toBe(i18n.t('enums.simulated_ai_outcome.SKIPPED'));
    expect(rows[1]?.value).not.toBe('SKIPPED');
  });

  it('explains why the change ledger refuses a statement, and keeps a free-text reason', () => {
    expect(formatStepDetails({ reason: 'UPSERT' }, t)[0]?.value).toBe(
      en.enums.data_change_unrecorded_reason.UPSERT,
    );
    expect(formatStepDetails({ reason: 'Outside office hours' }, t)[0]?.value).toBe(
      'Outside office hours',
    );
  });

  it('labels query shapes and denied shapes, and passes an unknown shape through', () => {
    const rows = formatStepDetails(
      { query_shapes: ['JOIN', 'GROUP_BY'], shapes_analyzed: true, denied_shapes: ['JOIN', 'MYSTERY'] },
      t,
    );
    expect(rows[0]?.value).toEqual(['Join', 'GROUP BY']);
    expect(rows[1]?.value).toBe('Yes');
    expect(rows[2]?.value).toEqual(['Join', 'MYSTERY']);
  });

  it('renders the EFFECTIVE_PERMISSION contributing grants, one line each', () => {
    const rows = formatStepDetails(
      {
        query_admin_short_circuit: false,
        contributing_grants: [
          { source_kind: 'DIRECT', source_id: 'p-1' },
          { source_kind: 'GROUP', source_id: 'p-2', group_id: 'g-1', group_name: 'Data team', expires_at: '2026-10-01T00:00:00Z' },
          { source_kind: 'GROUP', source_id: 'p-3' },
        ],
        rejected_tables: [],
      },
      t,
    );
    expect(rows[0]).toMatchObject({ key: 'query_admin_short_circuit', value: 'No' });
    const grants = rows[1]?.value as string[];
    expect(grants).toHaveLength(3);
    expect(grants[0]).toBe('Direct grant · never expires');
    expect(grants[1]).toMatch(/^via group Data team · expires /);
    expect(grants[2]).toBe('Group grant · never expires');
    expect(rows[2]?.value).toEqual(['None']);
  });

  it('reports the query_admin_short_circuit case as a yes', () => {
    const rows = formatStepDetails({ query_admin_short_circuit: true }, t);
    expect(rows).toEqual([
      { key: 'query_admin_short_circuit', label: 'QUERY_ADMIN short-circuit', value: 'Yes' },
    ]);
  });

  it('formats reviewers, plan approvers and nested objects', () => {
    const rows = formatStepDetails(
      {
        reviewers: [
          { user_id: 'u-1', email: 'a@x.io', display_name: 'Ann' },
          { user_id: 'u-2', email: 'b@x.io' },
        ],
        plan_approvers: [{ role: 'REVIEWER', stage: 1 }, { user_id: 'u-9' }],
        predicates: [{ table_ref: 'orders', operator: 'EQ' }],
        tables: ['a', 'b'],
      },
      t,
    );
    expect(rows[0]?.value).toEqual(['Ann (a@x.io)', 'b@x.io']);
    expect(rows[1]?.value).toEqual(['Role REVIEWER · stage 1', 'User u-9']);
    expect(rows[2]?.value).toEqual(['Table ref: orders · Operator: EQ']);
    expect(rows[3]?.value).toEqual(['a', 'b']);
  });

  it('formats ISO instants as dates and leaves plain strings alone', () => {
    const rows = formatStepDetails(
      { scheduled_for: '2026-09-25T18:00:00Z', reason_text: 'Quarter close', nested: { a: null } },
      t,
    );
    expect(rows[0]?.value).not.toBe('2026-09-25T18:00:00Z');
    expect(rows[1]?.value).toBe('Quarter close');
    expect(rows[2]?.value).toBe('A: null');
  });

});

describe('extractRoutingPolicies', () => {
  it('returns null when the backend attached no list', () => {
    expect(extractRoutingPolicies({})).toBeNull();
    expect(extractRoutingPolicies({ policies: 'nope' })).toBeNull();
  });

  it('maps each entry, defaulting missing fields', () => {
    expect(
      extractRoutingPolicies({
        policies: [
          { policy_id: 'p-1', name: 'Block deletes', priority: 0, action: 'AUTO_REJECT', matched: true, decisive: true },
          { policy_id: 'p-2', name: 'Two approvals', priority: 1, action: 'REQUIRE_APPROVALS', required_approvals: 2, matched: false, decisive: false },
          { name: 'bare' },
          'not-an-object',
        ],
      }),
    ).toEqual([
      { policy_id: 'p-1', name: 'Block deletes', priority: 0, action: 'AUTO_REJECT', required_approvals: undefined, matched: true, decisive: true },
      { policy_id: 'p-2', name: 'Two approvals', priority: 1, action: 'REQUIRE_APPROVALS', required_approvals: 2, matched: false, decisive: false },
      { policy_id: '', name: 'bare', priority: 0, action: undefined, required_approvals: undefined, matched: false, decisive: false },
    ]);
  });
});

describe('formatStepDetails — masking, omission and enum values (#1066 review)', () => {
  it('keeps a MASKING step policies list and renders each as field → strategy', () => {
    const rows = formatStepDetails(
      {
        policies: [
          { policy_id: 'm-1', column_ref: 'customers.email', strategy: 'EMAIL', bare_column_name: false },
          { policy_id: 'm-2', column_ref: 'ssn', strategy: 'CUSTOM_THING' },
          { policy_id: 'm-3' },
        ],
      },
      t,
    );
    expect(rows[0]?.label).toBe('Policies');
    const lines = rows[0]?.value as string[];
    expect(lines[0]).toMatch(/^customers\.email → /);
    expect(lines[0]).not.toContain('EMAIL');
    expect(lines[1]).toBe('ssn → CUSTOM_THING');
    expect(lines[2]).toBe('Policy id: m-3');
  });

  it('renders API masks through the same line', () => {
    const rows = formatStepDetails({ masks: [{ field_ref: '$.card', strategy: 'FULL' }] }, t);
    expect((rows[0]?.value as string[])[0]).toMatch(/^\$\.card → /);
  });

  it('omits only the keys the caller names', () => {
    const details = { policies: [], matched_policy_name: 'p' };
    expect(formatStepDetails(details, t, ['policies']).map((r) => r.key)).toEqual([
      'matched_policy_name',
    ]);
    expect(formatStepDetails(details, t).map((r) => r.key)).toEqual(['policies', 'matched_policy_name']);
  });

  it('localises enum-valued keys and leaves unknown values raw', () => {
    const rows = formatStepDetails(
      {
        query_type: 'UPDATE',
        action: 'AUTO_REJECT',
        status: 'PENDING_REVIEW',
        risk_level: 'HIGH',
        scope: 'PIPELINE',
        approver_email: 'rev@x.io',
      },
      t,
    );
    const byKey = Object.fromEntries(rows.map((r) => [r.key, r.value]));
    expect(byKey.query_type).not.toBe('UPDATE');
    expect(byKey.action).toBe('Auto-reject');
    expect(byKey.status).toBe('Pending review');
    expect(byKey.risk_level).toBe('High');
    expect(byKey.scope).toBe('PIPELINE');
    expect(rows.find((r) => r.key === 'approver_email')?.label).toBe('Approver');
  });

  it('formats the bytes-scanned cap step with byte sizes and labelled enums (#941)', () => {
    const rows = formatStepDetails(
      {
        bytes_scanned_cap: 1_000_000_000_000,
        bytes_scanned_cap_source: 'GRANT',
        estimated_bytes_scanned: 2_500_000_000,
        bytes_scanned_cap_outcome: 'EXCEEDED',
      },
      t,
    );
    const byKey = Object.fromEntries(rows.map((r) => [r.key, r.value]));
    expect(byKey.bytes_scanned_cap).toBe('1 TB');
    expect(byKey.estimated_bytes_scanned).toBe('2.5 GB');
    expect(byKey.bytes_scanned_cap_source).toBe('Grant override');
    expect(byKey.bytes_scanned_cap_outcome).toBe(
      'Rejected: the estimate exceeds the bytes-scanned cap',
    );
  });

  it('formats the effective row cap and each grant\'s row limit (#946)', () => {
    const rows = formatStepDetails(
      {
        contributing_grants: [
          { source_kind: 'DIRECT', expires_at: null, row_limit_override: 50 },
          { source_kind: 'GROUP', group_name: 'analysts', expires_at: null },
        ],
        effective_row_cap: 50,
        row_cap_source: 'OVERRIDE',
        datasource_cap: 1000,
        global_ceiling: 10000,
      },
      t,
    );
    const byKey = Object.fromEntries(rows.map((r) => [r.key, r.value]));
    expect(byKey.contributing_grants).toEqual([
      'Direct grant · never expires · row limit 50',
      'via group analysts · never expires',
    ]);
    expect(byKey.effective_row_cap).toBe('50');
    expect(byKey.row_cap_source).toBe('Grant override');
    expect(rows.find((r) => r.key === 'row_cap_source')?.label).toBe('Row cap set by');
  });

  it('formats the data-budget step with labels, sizes and percentages (#942)', () => {
    const rows = formatStepDetails(
      {
        data_budget_name: 'Analysts daily',
        data_budget_action: 'REQUIRE_REVIEW',
        data_budget_used_percent: 105,
        data_budget_remaining_rows: 0,
        data_budget_remaining_bytes: 2_000_000_000,
      },
      t,
    );
    const byKey = Object.fromEntries(rows.map((r) => [r.key, r.value]));
    expect(byKey.data_budget_action).toBe('Send to human review');
    expect(byKey.data_budget_used_percent).toBe('105%');
    expect(byKey.data_budget_remaining_bytes).toBe('2 GB');
    expect(rows.find((r) => r.key === 'data_budget_name')?.label).toBe('Data budget name');
  });

  it('labels the decision hook outcome and failure (#945)', () => {
    const rows = formatStepDetails(
      { decision_hook_name: 'OPA', outcome: 'FAILED', failure: 'SIGNATURE_MISMATCH', latency_ms: 40 },
      t,
    );
    const byKey = Object.fromEntries(rows.map((r) => [r.key, r.value]));
    expect(byKey.outcome).toBe('Failed');
    expect(byKey.failure).toBe('Bad signature');
    expect(byKey.latency_ms).toBe('40');
    expect(formatStepDetails({ outcome: 'SOMETHING_ELSE' }, t)[0]?.value).toBe('SOMETHING_ELSE');
  });
});
