import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import '@/i18n';
import type { PendingReviewProgress } from '@/types/api';
import { ReviewProgressCell } from './ReviewProgressCell';

const progress: PendingReviewProgress = {
  current_stage: 1,
  stage_position: 1,
  total_stages: 1,
  required_approvals: 2,
  approvals_granted: 1,
  approvers: [{ id: 'u-ann', email: 'ann@example.com', display_name: 'Ann', role: 'REVIEWER' }],
};

describe('ReviewProgressCell', () => {
  it('shows the approval count and who approved', () => {
    render(<ReviewProgressCell progress={progress} />);
    expect(screen.getByText('1 of 2 approvals')).toBeInTheDocument();
    expect(screen.getByTestId('review-progress-approvers')).toHaveTextContent('Approved by Ann');
  });

  it('lists several approvers and names the delegator of a delegated approval', () => {
    render(
      <ReviewProgressCell
        progress={{
          ...progress,
          required_approvals: 3,
          approvals_granted: 2,
          approvers: [
            ...progress.approvers,
            {
              id: 'u-dee',
              email: 'dee@example.com',
              display_name: 'Dee',
              on_behalf_of: { id: 'u-olu', email: 'olu@example.com', display_name: 'Olu' },
            },
          ],
        }}
      />,
    );
    expect(screen.getByTestId('review-progress-approvers')).toHaveTextContent(
      'Approved by Ann, Dee (on behalf of Olu)',
    );
  });

  it('prefixes the stage on a multi-stage plan', () => {
    render(
      <ReviewProgressCell
        progress={{ ...progress, current_stage: 4, stage_position: 2, total_stages: 2 }}
      />,
    );
    expect(screen.getByText('Stage 2 of 2 · 1 of 2 approvals')).toBeInTheDocument();
  });

  it('omits the approver line until someone approves', () => {
    render(<ReviewProgressCell progress={{ ...progress, approvals_granted: 0, approvers: [] }} />);
    expect(screen.getByText('0 of 2 approvals')).toBeInTheDocument();
    expect(screen.queryByTestId('review-progress-approvers')).toBeNull();
  });

  it('renders a dash when the row carries no progress', () => {
    const { container } = render(<ReviewProgressCell progress={null} />);
    expect(container).toHaveTextContent('—');
    expect(screen.queryByTestId('review-progress')).toBeNull();
  });
});
