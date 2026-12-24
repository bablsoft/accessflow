import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { GovernancePresetItem } from '@/types/api';

const { getRules } = vi.hoisted(() => ({ getRules: vi.fn() }));

vi.mock('@/api/sqlReview', async () => {
  const actual = await vi.importActual<typeof import('@/api/sqlReview')>('@/api/sqlReview');
  return { ...actual, getSqlReviewRules: getRules };
});

const { GovernancePresetPreview } = await import('./GovernancePresetPreview');

function renderItems(items: GovernancePresetItem[]) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <GovernancePresetPreview items={items} />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const plan: GovernancePresetItem = {
  item_key: 'plan',
  kind: 'REVIEW_PLAN',
  name: 'Quick start — regulated',
  status: 'WILL_CREATE',
  review_plan: {
    requires_ai_review: true,
    requires_human_approval: true,
    min_approvals_required: 1,
    approval_timeout_hours: 48,
    escalation_after_hours: 24,
    nudge_interval_hours: 8,
    auto_approve_reads: false,
    // Out of order on purpose: stages render ascending.
    approvers: [
      { role: 'ADMIN', stage: 2 },
      { role: 'REVIEWER', stage: 1 },
    ],
  },
};

const policy: GovernancePresetItem = {
  item_key: 'policy_auto_approve_reads',
  kind: 'ROUTING_POLICY',
  name: 'Quick start — auto-approve reads',
  status: 'WILL_CREATE',
  routing_policy: { action: 'AUTO_APPROVE', reason: 'Read-only query.' },
};

const ruleset: GovernancePresetItem = {
  item_key: 'ruleset',
  kind: 'SQL_REVIEW_RULESET',
  name: 'Quick start — regulated',
  status: 'WILL_CREATE',
  sql_review_ruleset: {
    rules: [
      { rule_id: 'ddl_statement', severity: 'BLOCK' },
      { rule_id: 'brand_new_rule', severity: 'WARN' },
    ],
  },
};

describe('GovernancePresetPreview (#1436)', () => {
  beforeEach(() => {
    getRules.mockReset();
    getRules.mockResolvedValue([{ rule_id: 'ddl_statement', name: 'Schema change' }]);
  });

  it('describes a plan: approvals, approvers per stage in order, and its timers', () => {
    renderItems([plan]);
    expect(screen.getByText('Review plan')).toBeInTheDocument();
    expect(screen.getByText('Quick start — regulated')).toBeInTheDocument();
    expect(screen.getByText('Will be created')).toBeInTheDocument();
    const details = [...document.querySelectorAll('.af-preset-item-details li')].map(
      (li) => li.textContent,
    );
    expect(details).toEqual([
      'Approvals per stage: 1',
      // Worded as conditional: a preset never needs an AI provider (#1437).
      'AI review, where AI analysis is turned on',
      'Stage 1: Reviewer',
      'Stage 2: Admin',
      'Approval timeout: 48 h',
      'Escalates after: 24 h',
      'Reminds reviewers every: 8 h',
    ]);
  });

  it('says when a plan needs no human approval, and omits timers the server left out', () => {
    renderItems([
      {
        ...plan,
        review_plan: {
          requires_ai_review: false,
          requires_human_approval: false,
          min_approvals_required: 1,
          approval_timeout_hours: 24,
          auto_approve_reads: true,
          approvers: [
            { role: 'REVIEWER', stage: 1 },
            { role: 'ADMIN', stage: 1 },
          ],
        },
      },
    ]);
    expect(screen.getByText('No human approval required')).toBeInTheDocument();
    expect(screen.getByText('Auto-approve reads')).toBeInTheDocument();
    // Named as the fallback they are, not as a stage every query passes.
    expect(
      screen.getByText('If a query is still sent to review: Reviewer, Admin'),
    ).toBeInTheDocument();
    expect(screen.queryByText(/^Stage/)).toBeNull();
    expect(screen.queryByText(/AI review/)).toBeNull();
    expect(screen.queryByText(/Approvals per stage/)).toBeNull();
    expect(screen.queryByText(/Escalates after/)).toBeNull();
    expect(screen.queryByText(/Reminds reviewers/)).toBeNull();
  });

  it('describes a policy by its action', () => {
    renderItems([policy]);
    expect(screen.getByText('Action: Auto-approve')).toBeInTheDocument();
    expect(screen.getByText(/Approves a SELECT without a reviewer/)).toBeInTheDocument();
  });

  it('names the rules from the catalog, and shows the id of one it does not know', async () => {
    renderItems([ruleset]);
    expect(await screen.findByText('Schema change: Block')).toBeInTheDocument();
    expect(screen.getByText('brand_new_rule: Warn')).toBeInTheDocument();
    expect(screen.getByText('Every other rule keeps its default severity')).toBeInTheDocument();
  });

  it('still lists the rules when the catalog cannot be loaded', async () => {
    getRules.mockRejectedValue(new Error('boom'));
    renderItems([ruleset]);
    expect(await screen.findByText('ddl_statement: Block')).toBeInTheDocument();
  });

  it('explains a skipped item and links to the object in the way', () => {
    renderItems([
      { ...plan, status: 'SKIPPED', skip_reason: 'NAME_EXISTS', existing_id: 'plan-1' },
      { ...policy, status: 'SKIPPED', skip_reason: 'NAME_EXISTS', existing_id: 'pol-1' },
      { ...ruleset, status: 'SKIPPED', skip_reason: 'DEFAULT_RULESET_EXISTS', existing_id: 'rs-1' },
    ]);
    const rows = [...document.querySelectorAll<HTMLElement>('.af-preset-item')];
    expect(rows.map((r) => r.querySelector('a')?.getAttribute('href'))).toEqual([
      '/admin/review-plans?planId=plan-1',
      '/admin/routing-policies',
      '/admin/sql-review',
    ]);
    expect(within(rows[0]!).getByText('Already exists — skipped')).toBeInTheDocument();
    expect(rows[0]).toHaveTextContent('An object with this name already exists.');
    expect(rows[2]).toHaveTextContent('already has a default ruleset');
    // The preset's settings are not in force on a skipped item, so they are not listed.
    expect(document.querySelector('.af-preset-item-details')).toBeNull();
  });

  it('renders an item key it has no description for', () => {
    renderItems([{ ...policy, item_key: 'policy_from_a_newer_server' }]);
    expect(screen.getByText('Quick start — auto-approve reads')).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent('policy_from_a_newer_server');
  });
});
