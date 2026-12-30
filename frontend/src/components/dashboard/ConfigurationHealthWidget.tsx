import { Skeleton } from 'antd';
import { CheckCircleOutlined, QuestionCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EmptyState } from '@/components/common/EmptyState';
import { CHECKUP_PATH } from '@/components/common/navModel';
import { ActivityList } from '@/components/dashboard/ActivityList';
import { WidgetError } from '@/components/dashboard/WidgetError';
import { useConfigurationCheckup } from '@/hooks/useConfigurationCheckup';
import { CheckupCounts, SeverityTag } from '@/pages/admin/checkup/CheckupTags';
import {
  checkTitle,
  failedChecks,
  summarise,
} from '@/pages/admin/checkup/configurationCheckup';

const TOP_CHECKS = 3;

/** The open findings of the configuration checkup and its most severe problems (#1466). */
export function ConfigurationHealthWidget() {
  const { t } = useTranslation();
  const checkup = useConfigurationCheckup({ reuseRecent: true });

  if (checkup.isLoading) {
    return <Skeleton active paragraph={{ rows: 3 }} />;
  }
  if (checkup.isError || !checkup.data) {
    return <WidgetError error={checkup.error} onRetry={() => void checkup.refetch()} />;
  }
  const summary = summarise(checkup.data);
  if (summary.clear) {
    return (
      <EmptyState
        size="sm"
        icon={<CheckCircleOutlined className="u-text-lg" />}
        title={t('admin.checkup.all_clear')}
      />
    );
  }
  const failed = failedChecks(checkup.data);
  if (failed.length === 0) {
    // Some checks could not run and no other found anything, which is not a clean result.
    return (
      <EmptyState
        size="sm"
        icon={<QuestionCircleOutlined className="u-text-lg" />}
        title={t('admin.checkup.not_evaluated')}
        action={<Link to={CHECKUP_PATH}>{t('admin.hub.open_checkup')}</Link>}
      />
    );
  }
  return (
    <>
      <div className="u-mb-2">
        <CheckupCounts summary={summary} />
      </div>
      <ActivityList
        items={failed}
        maxRows={TOP_CHECKS}
        loading={false}
        emptyTitle={t('admin.checkup.all_clear')}
        rowKey={(check) => check.code}
        renderRow={(check) => ({
          pills: <SeverityTag severity={check.severity} />,
          primary: <Link to={CHECKUP_PATH}>{checkTitle(t, check.code)}</Link>,
        })}
        viewAllTo={CHECKUP_PATH}
      />
    </>
  );
}
