import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import type { QueryDetail, SqlReviewFinding } from '@/types/api';
import { QueryOutcomeCard } from './QueryOutcomeCard';

function show(over: Partial<QueryDetail>) {
  const onShowSqlReview = vi.fn();
  const query = {
    status: 'PENDING_REVIEW',
    review_plan_name: 'Prod plan',
    approval_timeout_hours: 24,
    matched_policy: null,
    review_decisions: [],
    ...over,
  } as QueryDetail;
  const view = render(
    <MemoryRouter>
      <QueryOutcomeCard query={query} onShowSqlReview={onShowSqlReview} />
    </MemoryRouter>,
  );
  return { ...view, onShowSqlReview };
}

describe('QueryOutcomeCard (#1452)', () => {
  it('renders the sentence that names the review plan, with no factor list', () => {
    show({ decision_explanation: { cause: 'REVIEW_PLAN_REQUIRES_REVIEW', factors: [] } });
    expect(screen.getByText('Why this outcome')).toBeInTheDocument();
    const card = screen.getByTestId('query-outcome');
    expect(card).toHaveTextContent(
      'The review plan "Prod plan" requires a reviewer\'s approval for this query.',
    );
    expect(within(card).queryByRole('list')).toBeNull();
  });

  it('quotes names as typed and shows the policy reason', () => {
    show({
      status: 'REJECTED',
      decision_explanation: { cause: 'ROUTING_POLICY_REJECTED', factors: [] },
      matched_policy: {
        policy_id: 'p-1',
        policy_name: 'R&D <prod>',
        action: 'AUTO_REJECT',
        reason: 'ask first',
      },
    });
    const card = screen.getByTestId('query-outcome');
    expect(card).toHaveTextContent('Routing policy "R&D <prod>" rejected this query automatically.');
    expect(card).toHaveTextContent('Policy reason: ask first');
  });

  it('lists the factors and takes the reader to the SQL review findings', () => {
    const { onShowSqlReview } = show({
      decision_explanation: {
        cause: 'REVIEW_PLAN_REQUIRES_REVIEW',
        factors: ['SQL_REVIEW_BLOCK', 'DATA_BUDGET_EXHAUSTED'],
      },
      sql_review_findings: [{ rule_id: 'select_star' } as SqlReviewFinding],
    });
    expect(screen.getByText("This query needs a reviewer's approval.")).toBeInTheDocument();
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    fireEvent.click(screen.getByRole('button', { name: 'Show the findings' }));
    expect(onShowSqlReview).toHaveBeenCalledOnce();
  });

  it('offers no findings link when the response carries none', () => {
    show({
      decision_explanation: { cause: 'REVIEW_PLAN_REQUIRES_REVIEW', factors: ['SQL_REVIEW_BLOCK'] },
    });
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('links a pre-approval that does not cover the query to My access', () => {
    show({
      decision_explanation: {
        cause: 'REVIEW_PLAN_REQUIRES_REVIEW',
        factors: ['PRE_APPROVAL_NOT_COVERING'],
      },
    });
    expect(screen.getByRole('link', { name: 'See my access' })).toHaveAttribute(
      'href',
      '/my-access',
    );
  });

  it('renders nothing when there is nothing to explain', () => {
    const { container } = show({ status: 'EXECUTED' });
    expect(container).toBeEmptyDOMElement();
  });
});
