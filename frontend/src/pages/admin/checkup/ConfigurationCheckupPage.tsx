import { useMemo } from 'react';
import { Button, Skeleton } from 'antd';
import { CheckCircleOutlined, ExportOutlined, ReloadOutlined } from '@ant-design/icons';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { configurationCheckupKeys } from '@/api/admin';
import { EmptyState } from '@/components/common/EmptyState';
import { LoadError } from '@/components/common/LoadError';
import {
  activeNavEntry,
  flattenNav,
  visibleNavGroups,
  type NavEntry,
} from '@/components/common/navModel';
import { PageHeader } from '@/components/common/PageHeader';
import { buildNavGroups } from '@/components/common/Sidebar';
import { Page, PageBody, StatusTag, SurfaceCard } from '@/components/layout';
import { useConfigurationCheckup } from '@/hooks/useConfigurationCheckup';
import { useAuthStore } from '@/store/authStore';
import type { ConfigurationCheckResult, ConfigurationCheckup } from '@/types/api';
import { fmtDate, fmtNum } from '@/utils/dateFormat';
import { configurationCheckStatusLabel } from '@/utils/enumLabels';
import { CheckupCounts, SeverityTag } from './CheckupTags';
import {
  checkExplanation,
  checkTitle,
  failedChecks,
  findingDetail,
  fixTarget,
  summarise,
  uncheckedChecks,
} from './configurationCheckup';
import { useSwitchedOffSurfaceWork } from '@/hooks/useSwitchedOffSurfaceWork';
import './configuration-checkup.css';

/** Every configuration check with its result, what it means and where to fix it (#1466). */
export default function ConfigurationCheckupPage() {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const checkup = useConfigurationCheckup();

  return (
    <Page>
      <PageHeader
        title={t('admin.checkup.title')}
        subtitle={t('admin.checkup.subtitle')}
        docsAnchor="cfg-configuration-checkup"
        actions={
          <Button
            icon={<ReloadOutlined />}
            loading={checkup.isFetching}
            onClick={() =>
              void queryClient.invalidateQueries({ queryKey: configurationCheckupKeys.all })
            }
          >
            {t('admin.checkup.run_again')}
          </Button>
        }
      />
      <PageBody width="reading">
        {checkup.isError && (
          <div className="u-mb-4">
            <LoadError
              title={t('admin.checkup.load_error')}
              error={checkup.error}
              onRetry={() => void checkup.refetch()}
              retrying={checkup.isFetching}
            />
          </div>
        )}
        {checkup.isLoading && <Skeleton active paragraph={{ rows: 6 }} />}
        {/* The key replaces the content after every run, so an unchanged result is announced too. */}
        <div role="status">
          {checkup.data && <CheckupResult key={checkup.dataUpdatedAt} checkup={checkup.data} />}
        </div>
        {checkup.data && <CheckupReport checkup={checkup.data} />}
      </PageBody>
    </Page>
  );
}

function CheckupResult({ checkup }: { checkup: ConfigurationCheckup }) {
  const { t } = useTranslation();
  const summary = summarise(checkup);
  return (
    <>
      <div className="af-checkup-summary">
        {!summary.clear && <CheckupCounts summary={summary} />}
        <span className="u-fg-muted u-text-xs">
          {t('admin.checkup.evaluated_at', { time: fmtDate(checkup.evaluated_at) })}
        </span>
      </div>
      {summary.clear && (
        <EmptyState
          icon={<CheckCircleOutlined />}
          title={t('admin.checkup.all_clear')}
          description={t('admin.checkup.all_clear_description')}
        />
      )}
    </>
  );
}

function CheckupReport({ checkup }: { checkup: ConfigurationCheckup }) {
  const { t } = useTranslation();
  const user = useAuthStore((s) => s.user);
  // A fix is linked only when the user's own menu offers it: the checkup covers areas its reader
  // may not be allowed to configure.
  const switchedOffWork = useSwitchedOffSurfaceWork(user);
  const navEntries = useMemo(
    () => (user ? flattenNav(visibleNavGroups(buildNavGroups(t), user, switchedOffWork)) : []),
    [t, user, switchedOffWork],
  );
  const failed = failedChecks(checkup);
  const errored = uncheckedChecks(checkup);
  const passed = checkup.checks.filter((c) => c.status === 'PASSED');

  return (
    <>
      {failed.length > 0 && (
        <section className="af-checkup-section" aria-labelledby="af-checkup-failed">
          <h2 id="af-checkup-failed" className="af-checkup-heading">
            {t('admin.checkup.failed_heading')}
          </h2>
          <ul className="af-checkup-list">
            {failed.map((check) => (
              <li key={check.code} data-testid={`checkup-${check.code}`}>
                <FailedCheck check={check} navEntries={navEntries} />
              </li>
            ))}
          </ul>
        </section>
      )}
      {errored.length > 0 && (
        <section className="af-checkup-section" aria-labelledby="af-checkup-errored">
          <h2 id="af-checkup-errored" className="af-checkup-heading">
            {t('admin.checkup.not_evaluated')}
          </h2>
          <SurfaceCard padded>
            <p className="af-checkup-explanation">{t('admin.checkup.not_evaluated_description')}</p>
            <CheckTitles checks={errored} />
          </SurfaceCard>
        </section>
      )}
      {passed.length > 0 && (
        <SurfaceCard
          padded
          collapsible
          defaultCollapsed
          title={t('admin.checkup.passed_heading', { value: fmtNum(passed.length) })}
        >
          <p className="af-checkup-explanation">{t('admin.checkup.passed_description')}</p>
          <CheckTitles checks={passed} />
        </SurfaceCard>
      )}
    </>
  );
}

function CheckTitles({ checks }: { checks: ConfigurationCheckResult[] }) {
  const { t } = useTranslation();
  return (
    <ul className="af-checkup-findings">
      {checks.map((check) => (
        <li key={check.code} className="af-checkup-finding">
          <span className="af-checkup-finding-text">{checkTitle(t, check.code)}</span>
          <StatusTag tone={check.status === 'PASSED' ? 'success' : 'neutral'} size="sm">
            {configurationCheckStatusLabel(t, check.status === 'PASSED' ? 'PASSED' : 'ERROR')}
          </StatusTag>
        </li>
      ))}
    </ul>
  );
}

function FailedCheck({
  check,
  navEntries,
}: {
  check: ConfigurationCheckResult;
  navEntries: NavEntry[];
}) {
  const { t } = useTranslation();
  const rows = check.findings.map((finding, index) => {
    const fix = fixTarget(check.code, finding);
    return {
      key: index,
      name: finding.subject_name,
      detail: findingDetail(t, check.code, finding),
      settingsPath: fix?.kind === 'subject' && activeNavEntry(navEntries, fix.to) ? fix.to : null,
    };
  });
  const more = check.finding_count - check.findings.length;
  const listed = rows.filter((r) => r.name !== undefined || r.detail !== undefined);

  return (
    <SurfaceCard
      padded
      title={checkTitle(t, check.code)}
      extra={
        <span className="u-ml-auto">
          <SeverityTag severity={check.severity} />
        </span>
      }
    >
      <p className="af-checkup-explanation">{checkExplanation(t, check.code)}</p>
      {listed.length > 0 && (
        <ul className="af-checkup-findings">
          {listed.map((row) => (
            <li key={row.key} className="af-checkup-finding">
              <span className="af-checkup-finding-text">
                {row.name !== undefined && <strong>{row.name}</strong>}
                {row.detail !== undefined && <span className="u-fg-muted">{row.detail}</span>}
              </span>
              {row.settingsPath && (
                <Link
                  to={row.settingsPath}
                  aria-label={t('admin.checkup.open_datasource_aria', { name: row.name ?? '' })}
                >
                  {t('admin.checkup.open_datasource')}
                </Link>
              )}
            </li>
          ))}
        </ul>
      )}
      {more > 0 && (
        <p className="af-checkup-more">{t('admin.checkup.more_findings', { value: fmtNum(more) })}</p>
      )}
      <CheckFix check={check} navEntries={navEntries} />
    </SurfaceCard>
  );
}

/** The one link for a check whose findings are all fixed on the same page. */
function CheckFix({
  check,
  navEntries,
}: {
  check: ConfigurationCheckResult;
  navEntries: NavEntry[];
}) {
  const { t } = useTranslation();
  const first = check.findings[0];
  const fix = first ? fixTarget(check.code, first) : null;
  if (fix?.kind === 'external') {
    return (
      <p className="af-checkup-fix">
        <a
          href={fix.href}
          target="_blank"
          rel="noopener noreferrer"
          aria-label={t('admin.checkup.release_notes_aria')}
        >
          {t('admin.checkup.release_notes')} <ExportOutlined aria-hidden />
        </a>
      </p>
    );
  }
  const page = fix?.kind === 'page' ? activeNavEntry(navEntries, fix.to) : null;
  if (!page) return null;
  return (
    <p className="af-checkup-fix">
      <Link to={page.item.to}>{t('admin.checkup.open_page', { page: page.item.label })}</Link>
    </p>
  );
}
