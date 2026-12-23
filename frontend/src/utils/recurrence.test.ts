import { describe, expect, it } from 'vitest';
import type { TFunction } from 'i18next';
import dayjs from 'dayjs';
import i18n from '@/i18n';
import {
  apiSeriesState,
  canExecuteManually,
  cronLooksValid,
  isRecurrenceInvalid,
  recurrenceRuleLabel,
} from './recurrence';

const t = i18n.t.bind(i18n) as unknown as TFunction;
const tomorrow = dayjs().add(1, 'day');

describe('cronLooksValid', () => {
  it('accepts a 6-field expression and rejects everything else', () => {
    expect(cronLooksValid('0 0 8 * * MON')).toBe(true);
    expect(cronLooksValid('0 8 * * MON')).toBe(false);
    expect(cronLooksValid('every monday')).toBe(false);
  });
});

describe('isRecurrenceInvalid', () => {
  it('never blocks a request that does not recur', () => {
    expect(isRecurrenceInvalid('none', '', null)).toBe(false);
  });

  it('needs a rule and an end time in the future', () => {
    expect(isRecurrenceInvalid('interval', 'PT1H', tomorrow)).toBe(false);
    expect(isRecurrenceInvalid('interval', ' ', tomorrow)).toBe(true);
    expect(isRecurrenceInvalid('interval', 'PT1H', null)).toBe(true);
    expect(isRecurrenceInvalid('interval', 'PT1H', dayjs().subtract(1, 'minute'))).toBe(true);
  });

  it('checks the shape of a cron rule', () => {
    expect(isRecurrenceInvalid('cron', '0 0 8 * * MON', tomorrow)).toBe(false);
    expect(isRecurrenceInvalid('cron', '0 8 * * MON', tomorrow)).toBe(true);
  });
});

describe('recurrenceRuleLabel', () => {
  it('names a preset, marks cron as UTC and leaves other durations as written', () => {
    expect(recurrenceRuleLabel(t, 'PT1H')).toBe('Every hour');
    expect(recurrenceRuleLabel(t, '0 0 8 * * MON')).toBe('0 0 8 * * MON (UTC)');
    expect(recurrenceRuleLabel(t, 'PT2S')).toBe('PT2S');
  });
});

describe('apiSeriesState', () => {
  const series = { status: 'APPROVED' as const, recurrence_rule: 'PT1H' };

  it('is null for a request that does not recur or is not approved yet', () => {
    expect(apiSeriesState({ status: 'APPROVED' })).toBeNull();
    expect(apiSeriesState({ ...series, status: 'PENDING_REVIEW' })).toBeNull();
    expect(apiSeriesState({ ...series, status: 'REJECTED' })).toBeNull();
  });

  it('derives the state of a series', () => {
    expect(apiSeriesState({ ...series, recurrence_next_run_at: '2026-12-24T00:00:00Z' })).toBe('active');
    expect(apiSeriesState(series)).toBe('completed');
    expect(apiSeriesState({ ...series, recurrence_halted_reason: 'PERMISSION_LOST' })).toBe('halted');
    expect(apiSeriesState({ ...series, status: 'CANCELLED' })).toBe('cancelled');
  });
});

describe('canExecuteManually', () => {
  it('leaves a series and its occurrences to the scheduler', () => {
    expect(canExecuteManually({ status: 'APPROVED' })).toBe(true);
    expect(canExecuteManually({ status: 'PENDING_REVIEW' })).toBe(false);
    expect(canExecuteManually({ status: 'APPROVED', recurrence_rule: 'PT1H' })).toBe(false);
    expect(canExecuteManually({ status: 'APPROVED', recurring_parent_id: 'r-1' })).toBe(false);
  });
});
