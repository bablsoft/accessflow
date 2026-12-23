import { Alert } from 'antd';
import { SyncOutlined } from '@ant-design/icons';
import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { apiRecurrenceHaltReasonLabel } from '@/utils/enumLabels';
import { fmtDate } from '@/utils/dateFormat';
import { apiSeriesState, recurrenceRuleLabel } from '@/utils/recurrence';
import type { ApiRequest } from '@/types/api';

/** Says where a recurring series stands, or that a request is one run of a series (#979). */
export function ApiSeriesBanner({ request }: { request: ApiRequest }) {
  const { t } = useTranslation();

  if (request.recurring_parent_id) {
    return (
      <Alert
        type="info"
        showIcon
        icon={<SyncOutlined />}
        data-testid="occurrence-banner"
        title={t('apiGov.recurrence.occurrenceTitle')}
        action={
          <Link to={`/api-requests/${request.recurring_parent_id}`}>
            {t('apiGov.recurrence.viewSeries')}
          </Link>
        }
      />
    );
  }

  const state = apiSeriesState(request);
  if (!state) return null;

  const description = () => {
    switch (state) {
      case 'active':
        return t('apiGov.recurrence.activeBody', {
          rule: recurrenceRuleLabel(t, request.recurrence_rule ?? ''),
          next: fmtDate(request.recurrence_next_run_at ?? ''),
          until: fmtDate(request.recurrence_until ?? ''),
        });
      case 'halted':
        return t('apiGov.recurrence.haltedBody', {
          reason: apiRecurrenceHaltReasonLabel(t, request.recurrence_halted_reason ?? ''),
        });
      case 'completed':
        return t('apiGov.recurrence.completedBody');
      case 'cancelled':
        return t('apiGov.recurrence.cancelledBody');
    }
  };

  return (
    <Alert
      type={state === 'halted' ? 'warning' : 'info'}
      showIcon
      icon={<SyncOutlined />}
      data-testid="recurrence-banner"
      title={t(`apiGov.recurrence.title_${state}`)}
      description={description()}
    />
  );
}
