import { describe, expect, it } from 'vitest';
import { render } from '@testing-library/react';
import { ApprovalTimeline, type TimelineStage } from './ApprovalTimeline';

function dotStyleAt(container: HTMLElement, index: number): string {
  const dots = container.querySelectorAll<HTMLElement>('.af-timeline-dot');
  const dot = dots[index];
  if (!dot) throw new Error(`No dot at index ${index}`);
  return dot.getAttribute('style') ?? '';
}

describe('ApprovalTimeline', () => {
  it('renders a stage label and who-line', () => {
    const stages: TimelineStage[] = [
      { label: 'Submitted', who: 'alice', done: true },
    ];
    const { getByText } = render(<ApprovalTimeline stages={stages} />);
    expect(getByText('Submitted')).toBeInTheDocument();
    expect(getByText('alice')).toBeInTheDocument();
  });

  it('renders approver rows as "Name (Role) — Status", toned by decision', () => {
    const stages: TimelineStage[] = [
      {
        label: 'Human review',
        who: '1 of 2 approvals',
        active: true,
        approvers: [
          { key: 'a', name: 'Alice', role: 'Reviewer', status: 'Approved', tone: 'approved' },
          { key: 'b', name: 'Any Admin', status: 'Pending', tone: 'pending' },
        ],
      },
    ];
    const { container, getByText, queryByText } = render(<ApprovalTimeline stages={stages} />);
    const rows = container.querySelectorAll('.af-timeline-approvers li');
    expect(rows).toHaveLength(2);
    expect(rows[0]).toHaveTextContent('Alice (Reviewer) — Approved');
    expect(rows[1]).toHaveTextContent('Any Admin — Pending');
    expect(getByText('Approved').getAttribute('style')).toContain('--risk-low');
    expect(getByText('Pending').getAttribute('style')).toContain('--fg-muted');
    expect(queryByText('()')).toBeNull();
  });

  it('renders no approver list for a stage without approvers', () => {
    const { container } = render(
      <ApprovalTimeline stages={[{ label: 'Execute', who: '—', approvers: [] }]} />,
    );
    expect(container.querySelector('.af-timeline-approvers')).toBeNull();
  });

  it('uses risk-low color for the dot of a done stage with LOW riskLevel', () => {
    const stages: TimelineStage[] = [
      { label: 'AI analysis', who: 'anthropic', done: true, riskLevel: 'LOW' },
    ];
    const { container } = render(<ApprovalTimeline stages={stages} />);
    expect(dotStyleAt(container, 0)).toContain('--risk-low');
  });

  it('uses risk-high color for the dot of a done stage with HIGH riskLevel', () => {
    const stages: TimelineStage[] = [
      { label: 'AI analysis', who: 'anthropic', done: true, riskLevel: 'HIGH' },
    ];
    const { container } = render(<ApprovalTimeline stages={stages} />);
    expect(dotStyleAt(container, 0)).toContain('--risk-high');
  });

  it('uses risk-crit color for CRITICAL riskLevel', () => {
    const stages: TimelineStage[] = [
      { label: 'AI analysis', who: 'anthropic', done: true, riskLevel: 'CRITICAL' },
    ];
    const { container } = render(<ApprovalTimeline stages={stages} />);
    expect(dotStyleAt(container, 0)).toContain('--risk-crit');
  });

  it('rejected/failed takes precedence over riskLevel', () => {
    const stages: TimelineStage[] = [
      {
        label: 'AI analysis',
        who: 'anthropic',
        done: true,
        rejected: true,
        riskLevel: 'LOW',
      },
    ];
    const { container } = render(<ApprovalTimeline stages={stages} />);
    expect(dotStyleAt(container, 0)).toContain('--risk-crit');
  });

  it('falls back to risk-low when no riskLevel is supplied on a done stage', () => {
    const stages: TimelineStage[] = [
      { label: 'Submitted', who: 'alice', done: true },
    ];
    const { container } = render(<ApprovalTimeline stages={stages} />);
    expect(dotStyleAt(container, 0)).toContain('--risk-low');
  });

  it('uses fg-muted color for a skipped stage', () => {
    const stages: TimelineStage[] = [
      { label: 'AI analysis skipped', who: 'skipped', skipped: true },
    ];
    const { container } = render(<ApprovalTimeline stages={stages} />);
    expect(dotStyleAt(container, 0)).toContain('--fg-muted');
  });
});
