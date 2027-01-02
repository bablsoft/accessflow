import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import type { AiIssue } from '@/types/api';
import { IssueCard } from './IssueCard';

const issue: AiIssue = {
  severity: 'HIGH',
  category: 'PERFORMANCE',
  message: 'Full table scan',
  suggestion: 'Add a WHERE clause',
};

describe('IssueCard', () => {
  it('is a button that says whether the details are open, and points at them', () => {
    render(<IssueCard issue={issue} />);
    const header = screen.getByRole('button', { name: /Full table scan/ });
    expect(header).toHaveAttribute('aria-expanded', 'false');
    expect(header).not.toHaveAttribute('aria-controls');
    expect(screen.queryByText('Add a WHERE clause')).toBeNull();

    fireEvent.click(header);
    expect(header).toHaveAttribute('aria-expanded', 'true');
    expect(document.getElementById(header.getAttribute('aria-controls')!)).toHaveTextContent(
      'Add a WHERE clause',
    );
  });
});
