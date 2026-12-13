import { apiClient } from './client';
import type {
  BulkReviewDecisionResponse,
  PendingReviewsPage,
  ReviewDecisionResult,
  ReviewDecisionType,
} from '@/types/api';

const BASE = '/api/v1/reviews';

export interface PendingReviewsFilters {
  page?: number;
  size?: number;
  /** Spring sort expression, e.g. `createdAt,desc`. */
  sort?: string;
}

export const reviewKeys = {
  all: ['reviews'] as const,
  pending: () => ['reviews', 'pending'] as const,
  pendingFor: (filters: PendingReviewsFilters) =>
    ['reviews', 'pending', filters] as const,
};

export async function listPendingReviews(
  filters: PendingReviewsFilters = {},
): Promise<PendingReviewsPage> {
  const params: Record<string, number | string> = {};
  if (typeof filters.page === 'number') params.page = filters.page;
  if (typeof filters.size === 'number') params.size = filters.size;
  if (filters.sort) params.sort = filters.sort;
  const { data } = await apiClient.get<PendingReviewsPage>(`${BASE}/pending`, { params });
  return data;
}

export async function approveQuery(
  queryId: string,
  comment?: string,
): Promise<ReviewDecisionResult> {
  const { data } = await apiClient.post<ReviewDecisionResult>(
    `${BASE}/${queryId}/approve`,
    { comment: comment ?? null },
  );
  return data;
}

export async function rejectQuery(
  queryId: string,
  comment: string,
): Promise<ReviewDecisionResult> {
  const { data } = await apiClient.post<ReviewDecisionResult>(
    `${BASE}/${queryId}/reject`,
    { comment },
  );
  return data;
}

export async function requestChanges(
  queryId: string,
  comment: string,
): Promise<ReviewDecisionResult> {
  const { data } = await apiClient.post<ReviewDecisionResult>(
    `${BASE}/${queryId}/request-changes`,
    { comment },
  );
  return data;
}

export type PushDecision = 'APPROVE' | 'REJECT';

export interface PushDecisionInput {
  decision: PushDecision;
  stepUpToken: string;
  comment?: string;
}

/**
 * Commits an approve/reject from the one-tap push flow (AF-444). The step-up token proves the
 * reviewer re-verified; the server still enforces the self-approval and eligibility guards.
 */
export async function decideFromPush(
  queryId: string,
  input: PushDecisionInput,
): Promise<ReviewDecisionResult> {
  const { data } = await apiClient.post<ReviewDecisionResult>(`${BASE}/${queryId}/decide`, {
    decision: input.decision,
    comment: input.comment ?? null,
    step_up_token: input.stepUpToken,
  });
  return data;
}

export interface BulkDecisionInput {
  queryIds: string[];
  decision: ReviewDecisionType;
  comment?: string;
}

export async function bulkDecideReviews(
  input: BulkDecisionInput,
): Promise<BulkReviewDecisionResponse> {
  const { data } = await apiClient.post<BulkReviewDecisionResponse>(`${BASE}/bulk`, {
    query_ids: input.queryIds,
    decision: input.decision,
    comment: input.comment ?? null,
  });
  return data;
}
