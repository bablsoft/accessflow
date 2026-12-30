import { useEffect, type ReactNode } from 'react';
import axios from 'axios';
import { Alert, App, Button, Drawer, Skeleton, Space } from 'antd';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { getMyDatasourceAccess, myAccessKeys } from '@/api/myAccess';
import type { MyDatasourceAccess, MyDatasourceAccessDetail, QueryShape } from '@/types/api';
import { apiErrorMessage } from '@/utils/apiErrors';
import { fmtDate } from '@/utils/dateFormat';
import { myAccessSourceLabel, QUERY_SHAPES, queryShapeLabel } from '@/utils/enumLabels';
import { tableScope } from '@/utils/myAccess';
import { formatBytes } from '@/utils/queryPlan';
import { showApiError } from '@/utils/showApiError';
import { CapabilityTags, ExpiryTag } from './MyAccessTags';

interface Props {
  /** The row whose details are open, or null when the drawer is closed. */
  access: MyDatasourceAccess | null;
  /** The caller's role is not bound by the grants shown, so the drawer says so too. */
  queryAdmin?: boolean;
  onClose: () => void;
}

/** What the caller may do on one datasource, and through which grants (#1451). Read-only. */
export function MyAccessDetailDrawer({ access, queryAdmin = false, onClose }: Props) {
  const { t } = useTranslation();
  return (
    <Drawer
      open={!!access}
      onClose={onClose}
      size={640}
      title={access ? t('myAccess.drawer_title', { name: access.name }) : ''}
      destroyOnHidden
    >
      {access && queryAdmin && (
        <Alert
          type="info"
          showIcon
          role="status"
          className="u-mb-4"
          data-testid="my-access-detail-query-admin"
          title={t('myAccess.query_admin')}
        />
      )}
      {access && (
        <MyAccessDetail
          key={access.datasource_id}
          datasourceId={access.datasource_id}
          onGone={onClose}
        />
      )}
    </Drawer>
  );
}

function isNotFound(err: unknown): boolean {
  return axios.isAxiosError(err) && err.response?.status === 404;
}

function MyAccessDetail({ datasourceId, onGone }: { datasourceId: string; onGone: () => void }) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const detail = useQuery({
    queryKey: myAccessKeys.datasource(datasourceId),
    queryFn: () => getMyDatasourceAccess(datasourceId),
    // A 404 means the grant has ended, which a retry cannot change.
    retry: false,
  });

  // The grant ended after the list was loaded: say so, close, and bring the list up to date.
  // While a fetch runs the error may be left over from an earlier opening, so it is not acted on.
  const gone = !detail.isFetching && isNotFound(detail.error) ? detail.error : null;
  useEffect(() => {
    if (!gone) return;
    showApiError(message, gone, (e) => apiErrorMessage(e, () => t('myAccess.detail_load_failed')));
    void queryClient.invalidateQueries({ queryKey: myAccessKeys.overview() });
    onGone();
  }, [gone, message, queryClient, onGone, t]);

  if (gone) return null;
  if (detail.isLoadingError) {
    return (
      <Alert
        type="error"
        showIcon
        data-testid="my-access-detail-error"
        title={apiErrorMessage(detail.error, () => t('myAccess.detail_load_failed'))}
        action={
          <Button size="small" onClick={() => void detail.refetch()}>
            {t('common.retry')}
          </Button>
        }
      />
    );
  }
  if (!detail.data) return <Skeleton active />;
  return <MyAccessSections detail={detail.data} />;
}

function DetailSection({
  title,
  hint,
  testId,
  children,
}: {
  title: string;
  hint?: string;
  testId: string;
  children: ReactNode;
}) {
  return (
    <section className="u-mb-5" data-testid={testId}>
      <h3 className="u-text-md u-fw-600 u-mt-0 u-mb-1">{title}</h3>
      {hint && <div className="muted u-text-xs u-mb-2">{hint}</div>}
      {children}
    </section>
  );
}

/** A list of object names; the whole section is left out when there are none. */
function NameSection({
  title,
  hint,
  testId,
  names,
}: {
  title: string;
  hint?: string;
  testId: string;
  names: string[];
}) {
  if (names.length === 0) return null;
  return (
    <DetailSection title={title} hint={hint} testId={testId}>
      <NameList names={names} />
    </DetailSection>
  );
}

function NameList({ names }: { names: string[] }) {
  return (
    <ul className="u-m-0 u-px-4">
      {names.map((name) => (
        <li key={name} className="mono u-text-sm">
          {name}
        </li>
      ))}
    </ul>
  );
}

function MyAccessSections({ detail }: { detail: MyDatasourceAccessDetail }) {
  const { t } = useTranslation();
  const scope = tableScope(detail);
  const denied = detail.denied_schemas.length > 0 || detail.denied_tables.length > 0;
  const values = (entries: { value: string }[]) => entries.map((e) => e.value);
  const shapeName = (value: string) =>
    (QUERY_SHAPES as readonly string[]).includes(value)
      ? queryShapeLabel(t, value as QueryShape)
      : value;

  return (
    <>
      <DetailSection title={t('myAccess.section_sources')} testId="my-access-sources">
        <Space orientation="vertical" size={8} className="u-w-full">
          {detail.sources.map((source, index) => (
            // The server sends no grant id: a source is identified by its position.
            <div key={index} className="u-flex u-items-center u-gap-2 u-wrap">
              <span className="u-fw-500">{myAccessSourceLabel(t, source)}</span>
              <CapabilityTags access={source} />
              <ExpiryTag expiresAt={source.expires_at} />
              {source.expires_at && (
                <span className="muted u-text-xs">{fmtDate(source.expires_at)}</span>
              )}
              {/* Not gated on the Request access surface: it appears only on access a request
                  already granted, so it leads to history, never to a new request. */}
              {source.access_request_id && (
                <Link to="/access-requests">{t('myAccess.view_requests')}</Link>
              )}
            </div>
          ))}
        </Space>
      </DetailSection>

      <DetailSection
        title={t('myAccess.section_scope')}
        hint={
          scope.schemas.length > 0 && scope.tables.length > 0 ? t('myAccess.scope_hint') : undefined
        }
        testId="my-access-scope"
      >
        {scope.everything && (
          <div>{denied ? t('myAccess.every_table_except_denied') : t('myAccess.every_table')}</div>
        )}
        {scope.schemas.length > 0 && (
          <div className="u-mb-2">
            <div className="muted u-text-xs">{t('access.explorer.allowed_schemas')}</div>
            <NameList names={values(scope.schemas)} />
          </div>
        )}
        {scope.tables.length > 0 && (
          <div>
            <div className="muted u-text-xs">{t('access.explorer.allowed_tables')}</div>
            <NameList names={values(scope.tables)} />
          </div>
        )}
      </DetailSection>

      <NameSection
        title={t('access.explorer.denied_schemas')}
        testId="my-access-denied-schemas"
        names={values(detail.denied_schemas)}
      />
      <NameSection
        title={t('access.explorer.denied_tables')}
        testId="my-access-denied-tables"
        names={values(detail.denied_tables)}
      />
      <NameSection
        title={t('access.explorer.denied_columns')}
        testId="my-access-denied-columns"
        names={values(detail.denied_columns)}
      />
      <NameSection
        title={t('access.explorer.denied_shapes')}
        testId="my-access-denied-shapes"
        names={values(detail.denied_shapes).map(shapeName)}
      />
      <NameSection
        title={t('access.explorer.restricted_columns')}
        hint={t('myAccess.restricted_hint')}
        testId="my-access-restricted-columns"
        names={values(detail.restricted_columns)}
      />
      <NameSection
        title={t('access.explorer.section_masking')}
        hint={t('myAccess.masked_hint')}
        testId="my-access-masked"
        names={detail.masked_columns}
      />
      <NameSection
        title={t('myAccess.section_row_filter')}
        hint={t('myAccess.row_filter_hint')}
        testId="my-access-row-filter"
        names={detail.row_filtered_tables}
      />

      {detail.row_cap && (
        <DetailSection title={t('access.explorer.section_row_cap')} testId="my-access-row-cap">
          {t('access.explorer.table_limit_rows', { count: detail.row_cap.value })}
        </DetailSection>
      )}
      {detail.bytes_scanned_limit && (
        <DetailSection
          title={t('access.explorer.bytes_limit')}
          hint={t('myAccess.bytes_hint')}
          testId="my-access-bytes-limit"
        >
          {formatBytes(detail.bytes_scanned_limit.value)}
        </DetailSection>
      )}
      <NameSection
        title={t('access.explorer.section_table_limits')}
        testId="my-access-table-limits"
        names={detail.table_row_limits.map(
          (limit) =>
            `${limit.schema ? `${limit.schema}.${limit.table}` : limit.table} — ${t(
              'access.explorer.table_limit_rows',
              { count: limit.max_rows },
            )}`,
        )}
      />
    </>
  );
}
