import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import {
  apiResponseDiffKindColor,
  apiConnectorHealthColor,
  bulkInviteStatusColor,
  invitationStatusColor,
  apiDriftFindingKindColor,
  accessGrantStatusColor,
  anomalyStatusColor,
  attestationCampaignStatusColor,
  attestationItemDecisionColor,
  breakGlassStatusColor,
  deploymentOutcomeColor,
  driftColor,
  deploymentRollbackReviewStatusColor,
  deploymentTicketDecisionColor,
  grantUsageRecommendationColor,
  jobExecutionStatusColor,
  standingBypassKindColor,
  statusColor,
} from './statusColors';
import type {
  AttestationCampaignStatus,
  DeploymentOutcome,
  AttestationItemDecision,
  GrantUsageRecommendation,
  StandingBypassKind,
  BehaviorAnomalyStatus,
  BreakGlassEventStatus,
} from '@/types/api';

describe('anomalyStatusColor', () => {
  it('returns a distinct colour triple for each anomaly status', () => {
    const statuses: BehaviorAnomalyStatus[] = ['OPEN', 'ACKNOWLEDGED', 'DISMISSED'];
    for (const s of statuses) {
      const c = anomalyStatusColor(s);
      expect(c.fg).toMatch(/^var\(--/);
      expect(c.bg).toMatch(/^var\(--/);
      expect(c.border).toMatch(/^var\(--/);
    }
  });

  it('uses the critical palette for OPEN and the neutral palette for DISMISSED', () => {
    expect(anomalyStatusColor('OPEN').fg).toBe('var(--risk-crit)');
    expect(anomalyStatusColor('ACKNOWLEDGED').fg).toBe('var(--status-warn)');
    expect(anomalyStatusColor('DISMISSED').fg).toBe('var(--fg-muted)');
  });
});

describe('breakGlassStatusColor', () => {
  it('returns a colour triple for each break-glass status', () => {
    const statuses: BreakGlassEventStatus[] = ['PENDING_REVIEW', 'REVIEWED'];
    for (const s of statuses) {
      const c = breakGlassStatusColor(s);
      expect(c.fg).toMatch(/^var\(--/);
      expect(c.bg).toMatch(/^var\(--/);
      expect(c.border).toMatch(/^var\(--/);
    }
  });

  it('uses the critical palette for PENDING_REVIEW and the low palette for REVIEWED', () => {
    expect(breakGlassStatusColor('PENDING_REVIEW').fg).toBe('var(--risk-crit)');
    expect(breakGlassStatusColor('REVIEWED').fg).toBe('var(--risk-low)');
  });
});

describe('attestationCampaignStatusColor', () => {
  it('returns a colour triple for each campaign status', () => {
    const statuses: AttestationCampaignStatus[] = ['SCHEDULED', 'OPEN', 'CLOSED', 'CANCELLED'];
    for (const s of statuses) {
      const c = attestationCampaignStatusColor(s);
      expect(c.fg).toMatch(/^var\(--/);
      expect(c.bg).toMatch(/^var\(--/);
      expect(c.border).toMatch(/^var\(--/);
    }
  });

  it('uses the low palette for CLOSED and the neutral palette for CANCELLED', () => {
    expect(attestationCampaignStatusColor('OPEN').fg).toBe('var(--status-warn)');
    expect(attestationCampaignStatusColor('CLOSED').fg).toBe('var(--risk-low)');
    expect(attestationCampaignStatusColor('CANCELLED').fg).toBe('var(--fg-muted)');
  });
});

describe('attestationItemDecisionColor', () => {
  it('returns a colour triple for each item decision', () => {
    const decisions: AttestationItemDecision[] = ['PENDING', 'CERTIFIED', 'REVOKED'];
    for (const d of decisions) {
      const c = attestationItemDecisionColor(d);
      expect(c.fg).toMatch(/^var\(--/);
      expect(c.bg).toMatch(/^var\(--/);
      expect(c.border).toMatch(/^var\(--/);
    }
  });

  it('uses the low palette for CERTIFIED and the critical palette for REVOKED', () => {
    expect(attestationItemDecisionColor('CERTIFIED').fg).toBe('var(--risk-low)');
    expect(attestationItemDecisionColor('REVOKED').fg).toBe('var(--risk-crit)');
  });
});

describe('statusColor / accessGrantStatusColor smoke', () => {
  it('still resolves existing status palettes', () => {
    expect(statusColor('APPROVED').fg).toBe('var(--risk-low)');
    expect(accessGrantStatusColor('PENDING').fg).toBe('var(--status-info)');
  });
});

describe('grantUsageRecommendationColor', () => {
  const ALL: GrantUsageRecommendation[] = [
    'INSUFFICIENT_DATA',
    'NEVER_USED',
    'STALE',
    'OVER_SCOPED',
    'ACTIVE',
  ];

  it('returns a distinct colour triple for each recommendation', () => {
    const triples = ALL.map((r) => JSON.stringify(grantUsageRecommendationColor(r)));
    expect(new Set(triples).size).toBe(ALL.length);
  });

  /**
   * An undefined custom property is invalid at computed-value time, so the pill would silently
   * inherit its surrounding colour. Every token used here must exist in tokens.css.
   */
  it('only references design tokens that exist', () => {
    // Read from the project root: under jsdom import.meta.url is not a file: URL.
    const defined = readFileSync('src/styles/tokens.css', 'utf8');
    for (const recommendation of ALL) {
      const triple = grantUsageRecommendationColor(recommendation);
      for (const value of [triple.fg, triple.bg, triple.border]) {
        const token = /var\((--[a-z0-9-]+)\)/.exec(value)?.[1];
        expect(token, `${recommendation} -> ${value}`).toBeDefined();
        expect(defined, `${token} is not defined in tokens.css`).toContain(`${token}:`);
      }
    }
  });
});

describe('deploymentOutcomeColor (#696)', () => {
  const ALL: DeploymentOutcome[] = ['SUCCEEDED', 'FAILED', 'ROLLED_BACK'];

  it('maps outcomes onto the severity ramp', () => {
    expect(deploymentOutcomeColor('SUCCEEDED').fg).toBe('var(--risk-low)');
    expect(deploymentOutcomeColor('FAILED').fg).toBe('var(--risk-crit)');
    expect(deploymentOutcomeColor('ROLLED_BACK').fg).toBe('var(--status-warn)');
  });

  it('returns a distinct colour triple for each outcome', () => {
    const triples = ALL.map((o) => JSON.stringify(deploymentOutcomeColor(o)));
    expect(new Set(triples).size).toBe(ALL.length);
  });
});

describe('deploymentTicketDecisionColor (#994)', () => {
  it('maps an approved ticket to low risk and a rejected one to critical', () => {
    expect(deploymentTicketDecisionColor('APPROVED').fg).toBe('var(--risk-low)');
    expect(deploymentTicketDecisionColor('REJECTED').fg).toBe('var(--risk-crit)');
  });
});

describe('deploymentRollbackReviewStatusColor (#696)', () => {
  it('flags pending rollback reviews and settles reviewed ones', () => {
    expect(deploymentRollbackReviewStatusColor('PENDING_REVIEW').fg).toBe('var(--risk-crit)');
    expect(deploymentRollbackReviewStatusColor('REVIEWED').fg).toBe('var(--risk-low)');
  });
});

describe('driftColor (#743)', () => {
  it('warns on drift and settles an up-to-date environment', () => {
    expect(driftColor(true).fg).toBe('var(--status-warn)');
    expect(driftColor(false).fg).toBe('var(--risk-low)');
  });

  it('returns a full token triple in both states', () => {
    for (const drifted of [true, false]) {
      const triple = driftColor(drifted);
      expect(triple.bg).toMatch(/^var\(--/);
      expect(triple.border).toMatch(/^var\(--/);
    }
  });
});

describe('standingBypassKindColor', () => {
  const ALL: StandingBypassKind[] = ['QUERY_ADMIN', 'BREAK_GLASS'];

  it('returns a distinct colour triple for each kind, and none is a raw hex', () => {
    const triples = ALL.map((k) => standingBypassKindColor(k));
    expect(new Set(triples.map((c) => JSON.stringify(c))).size).toBe(ALL.length);
    for (const c of triples) {
      expect(c.fg).toMatch(/^var\(--/);
      expect(c.bg).toMatch(/^var\(--/);
      expect(c.border).toMatch(/^var\(--/);
    }
  });

  it('ranks QUERY_ADMIN above break-glass', () => {
    expect(standingBypassKindColor('QUERY_ADMIN').fg).toBe('var(--risk-crit)');
    expect(standingBypassKindColor('BREAK_GLASS').fg).toBe('var(--risk-high)');
  });
});

describe('jobExecutionStatusColor', () => {
  it('uses tokens and distinguishes every status and the abandoned state', () => {
    const success = jobExecutionStatusColor('SUCCESS');
    const failed = jobExecutionStatusColor('FAILED');
    const running = jobExecutionStatusColor('RUNNING');
    const abandoned = jobExecutionStatusColor('RUNNING', true);
    for (const c of [success, failed, running, abandoned]) {
      expect(c.fg).toMatch(/^var\(--/);
      expect(c.bg).toMatch(/^var\(--/);
      expect(c.border).toMatch(/^var\(--/);
    }
    expect(new Set([success.fg, failed.fg, running.fg, abandoned.fg]).size).toBe(4);
  });
});

describe('apiResponseDiffKindColor', () => {
  it('gives every diff kind a distinct token colour', () => {
    const colors = (['ADDED', 'REMOVED', 'CHANGED'] as const).map(apiResponseDiffKindColor);
    for (const c of colors) expect(c.fg).toMatch(/^var\(--/);
    expect(new Set(colors.map((c) => c.fg)).size).toBe(3);
  });
});

describe('apiConnectorHealthColor', () => {
  it('maps healthy to good, unhealthy to bad and unknown to neutral', () => {
    expect(apiConnectorHealthColor('HEALTHY').fg).toBe('var(--risk-low)');
    expect(apiConnectorHealthColor('UNHEALTHY').fg).toBe('var(--risk-crit)');
    expect(apiConnectorHealthColor('UNKNOWN').fg).toBe('var(--fg-muted)');
  });
});

describe('apiDriftFindingKindColor', () => {
  it('reads a removed operation as bad, an added one as info, the rest as warnings', () => {
    expect(apiDriftFindingKindColor('OPERATION_REMOVED').fg).toBe('var(--risk-crit)');
    expect(apiDriftFindingKindColor('OPERATION_ADDED').fg).toBe('var(--status-info)');
    for (const kind of ['SHAPE_CHANGED', 'DEPRECATED', 'CLASSIFICATION_FLIPPED'] as const) {
      expect(apiDriftFindingKindColor(kind).fg).toBe('var(--status-warn)');
    }
  });
});


describe('invitationStatusColor', () => {
  it('warns about an expired invitation and keeps a revoked one neutral', () => {
    expect(invitationStatusColor('PENDING').fg).toBe('var(--status-info)');
    expect(invitationStatusColor('ACCEPTED').fg).toBe('var(--risk-low)');
    expect(invitationStatusColor('EXPIRED').fg).toBe('var(--status-warn)');
    expect(invitationStatusColor('REVOKED').fg).toBe('var(--fg-muted)');
  });
});

describe('bulkInviteStatusColor', () => {
  it('keeps people who need nothing more neutral and marks a failure as bad', () => {
    expect(bulkInviteStatusColor('INVITED').fg).toBe('var(--risk-low)');
    expect(bulkInviteStatusColor('ALREADY_MEMBER').fg).toBe('var(--fg-muted)');
    expect(bulkInviteStatusColor('ALREADY_INVITED').fg).toBe('var(--fg-muted)');
    expect(bulkInviteStatusColor('INVALID').fg).toBe('var(--status-warn)');
    expect(bulkInviteStatusColor('FAILED').fg).toBe('var(--risk-crit)');
  });
});
