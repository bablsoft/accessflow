import type { Dayjs } from 'dayjs';
import type { SubmitQueryInput } from '@/api/queries';
import { EMPTY_AUTHORING_STATE, type AuthoringState } from '@/components/editor/useQueryAuthoring';
import type { RecurrenceMode } from '@/utils/recurrence';
import type { SubmissionReason } from '@/types/api';

interface SubmitFailure {
  error: unknown;
  request: SubmitQueryInput;
  /** Epoch ms. */
  at: number;
}

/** For a submission that has failed just now. */
export const failedSubmission = (error: unknown, request: SubmitQueryInput): SubmitFailure => ({
  error,
  request,
  at: Date.now(),
});

/**
 * What a tab keeps while another one is on screen, besides its `EditorTab`. Held by the page and
 * never stored: an analysis is server data, and a schedule is lost on a reload as it always was.
 */
export interface EditorTabMemory extends AuthoringState {
  scheduledFor: Dayjs | null;
  // #627 recurring series — mutually exclusive with scheduledFor (setting one clears the other).
  recurrenceMode: RecurrenceMode;
  recurrenceRule: string;
  recurrenceUntil: Dayjs | null;
  submissionReason: SubmissionReason;
  /** Why a submission failed, and what was sent. */
  submitFailure: SubmitFailure | null;
  /** Why `?resubmit=` filled nothing in. */
  resubmitProblem: { error: unknown } | null;
}

export const EMPTY_TAB_MEMORY: EditorTabMemory = {
  ...EMPTY_AUTHORING_STATE,
  scheduledFor: null,
  recurrenceMode: 'none',
  recurrenceRule: '',
  recurrenceUntil: null,
  submissionReason: 'USER_SUBMITTED',
  submitFailure: null,
  resubmitProblem: null,
};
