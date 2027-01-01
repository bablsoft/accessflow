import { apiClient } from './client';
import type {
  ChangeLedgerSettings,
  DataChangeLog,
  DataChangeRowsPage,
  PurgeRecordedValuesInput,
  PurgeRecordedValuesResult,
  RecordedValuesFilter,
  RecordedValuesTable,
  UpdateChangeLedgerSettingsInput,
} from '@/types/api';

const settingsPath = (datasourceId: string) => `/api/v1/datasources/${datasourceId}/change-ledger`;
const recordedPath = (datasourceId: string) => `${settingsPath(datasourceId)}/recorded-values`;
const changesPath = (queryId: string) => `/api/v1/queries/${queryId}/data-changes`;

export const changeLedgerKeys = {
  all: ['change-ledger'] as const,
  settings: (datasourceId: string) => ['change-ledger', 'settings', datasourceId] as const,
  recorded: (datasourceId: string, filter?: RecordedValuesFilter) =>
    ['change-ledger', 'recorded', datasourceId, ...(filter ? [filter] : [])] as const,
  allChanges: ['change-ledger', 'changes'] as const,
  changes: (queryId: string) => ['change-ledger', 'changes', queryId] as const,
  rows: (queryId: string, entryId: string, page: number, size: number) =>
    ['change-ledger', 'changes', queryId, entryId, page, size] as const,
};

export async function getChangeLedgerSettings(datasourceId: string): Promise<ChangeLedgerSettings> {
  const { data } = await apiClient.get<ChangeLedgerSettings>(settingsPath(datasourceId));
  return data;
}

export async function updateChangeLedgerSettings(
  datasourceId: string,
  input: UpdateChangeLedgerSettingsInput,
): Promise<ChangeLedgerSettings> {
  const { data } = await apiClient.put<ChangeLedgerSettings>(settingsPath(datasourceId), input);
  return data;
}

/** What is still recorded for a datasource, per table. Counts and dates only, never values. */
export async function listRecordedValues(
  datasourceId: string,
  filter: RecordedValuesFilter,
): Promise<RecordedValuesTable[]> {
  const { data } = await apiClient.get<{ tables: RecordedValuesTable[] }>(
    recordedPath(datasourceId),
    { params: filter },
  );
  return data.tables;
}

export async function purgeRecordedValues(
  datasourceId: string,
  input: PurgeRecordedValuesInput,
): Promise<PurgeRecordedValuesResult> {
  const { data } = await apiClient.post<PurgeRecordedValuesResult>(
    `${recordedPath(datasourceId)}/purge`,
    input,
  );
  return data;
}

export async function listDataChanges(queryId: string): Promise<DataChangeLog> {
  const { data } = await apiClient.get<DataChangeLog>(changesPath(queryId));
  return data;
}

export async function getDataChangeRows(
  queryId: string,
  entryId: string,
  page: number,
  size: number,
): Promise<DataChangeRowsPage> {
  const { data } = await apiClient.get<DataChangeRowsPage>(`${changesPath(queryId)}/${entryId}`, {
    params: { page, size },
  });
  return data;
}
