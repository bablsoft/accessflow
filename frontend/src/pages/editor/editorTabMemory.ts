import type { Dayjs } from 'dayjs';
import { EMPTY_AUTHORING_STATE, type AuthoringState } from '@/components/editor/useQueryAuthoring';
import type { RecurrenceMode } from '@/utils/recurrence';
import type { DatasourceAccessDenial, SubmissionReason } from '@/types/api';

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
  /** The last refused submission (#1450), kept with the statement it was about. */
  refusal: { denial: DatasourceAccessDenial; sql: string } | null;
  /** A submission is on its way, also when the tab was left meanwhile. */
  submitting: boolean;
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
  refusal: null,
  submitting: false,
  resubmitProblem: null,
};
