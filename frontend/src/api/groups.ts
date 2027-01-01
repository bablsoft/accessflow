import { apiClient } from './client';
import type {
  CreateUserGroupInput,
  PageEnvelope,
  UpdateUserGroupInput,
  UserGroup,
  UserGroupMember,
  UserGroupOption,
  UserGroupPage,
} from '@/types/api';

const BASE = '/api/v1/admin/groups';

export interface UserGroupListFilters {
  page?: number;
  size?: number;
  sort?: string;
  /** Keeps the rows whose name contains the text (#1476); the server takes at most 100 characters. */
  q?: string;
}

export const groupKeys = {
  all: ['groups'] as const,
  lists: () => ['groups', 'list'] as const,
  list: (filters: UserGroupListFilters) => ['groups', 'list', filters] as const,
  detail: (id: string) => ['groups', 'detail', id] as const,
  members: (id: string) => ['groups', 'members', id] as const,
  options: () => ['groups', 'options'] as const,
};

export async function listGroups(filters: UserGroupListFilters = {}): Promise<UserGroupPage> {
  const params: Record<string, string | number> = {};
  if (typeof filters.page === 'number') params.page = filters.page;
  if (typeof filters.size === 'number') params.size = filters.size;
  if (filters.sort) params.sort = filters.sort;
  if (filters.q) params.q = filters.q;
  const { data } = await apiClient.get<UserGroupPage>(BASE, { params });
  return data;
}

/**
 * For screens that manage groups or membership. A screen that only picks a group uses
 * `listGroupOptions`: the API refuses this list to every permission but GROUP_MANAGE.
 */
export async function listAllGroups(): Promise<UserGroup[]> {
  // Every page, not only the first: a group that is missing here reads as one that does not exist.
  // Sorted, because pages of an unsorted list may overlap.
  const groups: UserGroup[] = [];
  let page = 0;
  let pages = 1;
  while (page < pages) {
    const { data } = await apiClient.get<PageEnvelope<UserGroup>>(BASE, {
      params: { page, size: 500, sort: 'name,asc' },
    });
    groups.push(...data.content);
    pages = data.total_pages;
    page += 1;
  }
  return groups;
}

/** Every group of the organization, ordered by name. */
export async function listGroupOptions(): Promise<UserGroupOption[]> {
  const { data } = await apiClient.get<{ groups: UserGroupOption[] }>(`${BASE}/options`);
  return data.groups;
}

export async function getGroup(id: string): Promise<UserGroup> {
  const { data } = await apiClient.get<UserGroup>(`${BASE}/${id}`);
  return data;
}

export async function createGroup(input: CreateUserGroupInput): Promise<UserGroup> {
  const { data } = await apiClient.post<UserGroup>(BASE, input);
  return data;
}

export async function updateGroup(id: string, input: UpdateUserGroupInput): Promise<UserGroup> {
  const { data } = await apiClient.put<UserGroup>(`${BASE}/${id}`, input);
  return data;
}

export async function deleteGroup(id: string): Promise<void> {
  await apiClient.delete(`${BASE}/${id}`);
}

export async function listGroupMembers(id: string): Promise<UserGroupMember[]> {
  const { data } = await apiClient.get<{ members: UserGroupMember[] }>(`${BASE}/${id}/members`);
  return data.members;
}

export async function addGroupMember(id: string, userId: string): Promise<UserGroupMember> {
  const { data } = await apiClient.post<UserGroupMember>(`${BASE}/${id}/members`, {
    user_id: userId,
  });
  return data;
}

export async function removeGroupMember(id: string, userId: string): Promise<void> {
  await apiClient.delete(`${BASE}/${id}/members/${userId}`);
}
