import type { TFunction } from 'i18next';
import dayjs, { type Dayjs } from 'dayjs';
import type { ApiRequest } from '@/types/api';

export type RecurrenceMode = 'none' | 'interval' | 'cron';

/** Preset ISO-8601 durations offered in interval mode (#627). All clear the backend's PT5M floor. */
export const RECURRENCE_INTERVAL_PRESETS = [
  'PT15M',
  'PT30M',
  'PT1H',
  'PT6H',
  'PT12H',
  'P1D',
  'P7D',
] as const;

/** Mirrors the backend's `@Size(max = 255)` on `recurrence_rule`. */
export const MAX_RECURRENCE_RULE_LENGTH = 255;

/** Client-side shape check only — the server (`RecurrenceRule.parse`) is the source of truth. */
export function cronLooksValid(rule: string): boolean {
  return rule.trim().split(/\s+/).length === 6;
}

/** A recurring submission needs a rule and an end time in the future. */
export function isRecurrenceInvalid(
  mode: RecurrenceMode,
  rule: string,
  until: Dayjs | null,
): boolean {
  if (mode === 'none') return false;
  if (!rule.trim() || !until || !until.isAfter(dayjs())) return true;
  return mode === 'cron' && !cronLooksValid(rule);
}

/** A preset interval in words; any other rule as written, with cron marked as UTC. */
export function recurrenceRuleLabel(t: TFunction, rule: string): string {
  const preset = RECURRENCE_INTERVAL_PRESETS.find((p) => p === rule);
  if (preset) return t(`editor.recurrence_interval_${preset}`);
  return /\s/.test(rule.trim()) ? `${rule} (UTC)` : rule;
}

export type ApiSeriesState = 'active' | 'completed' | 'halted' | 'cancelled';

type RecurrenceFields = Pick<
  ApiRequest,
  | 'status'
  | 'recurrence_rule'
  | 'recurrence_next_run_at'
  | 'recurrence_halted_reason'
  | 'recurring_parent_id'
>;

/**
 * Where a recurring API request series stands (#979). There is no status of its own for it: the
 * parent stays APPROVED for its lifetime. Null for a request that does not recur, and for a series
 * that is still in review or was turned down.
 */
export function apiSeriesState(request: RecurrenceFields): ApiSeriesState | null {
  if (!request.recurrence_rule) return null;
  if (request.status === 'CANCELLED') return 'cancelled';
  if (request.recurrence_halted_reason) return 'halted';
  if (request.status !== 'APPROVED') return null;
  return request.recurrence_next_run_at ? 'active' : 'completed';
}

/** Only the scheduler runs a series and its occurrences; the server answers 409 to anyone else. */
export function canExecuteManually(request: RecurrenceFields): boolean {
  return (
    request.status === 'APPROVED' && !request.recurrence_rule && !request.recurring_parent_id
  );
}
