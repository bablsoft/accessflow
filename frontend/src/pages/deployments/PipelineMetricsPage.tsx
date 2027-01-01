import { Button, Skeleton } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadError, DetailRefreshError } from '@/components/common/DetailLoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { DeploymentMetricsPanel } from '@/components/deployments/DeploymentMetricsPanel';
import {
  deploymentVersionKeys,
  listPipelineEnvironmentVersions,
} from '@/api/deploymentVersions';

/**
 * One pipeline's metrics as a standalone route (#987). Deliberately unguarded, like
 * `PipelineVersionsPage`: the server answers 404-never-403, which is what lets a
 * `can_trigger`-only user reach the metrics of their own pipeline from `/deployments`.
 */
export default function PipelineMetricsPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pipelineId = '' } = useParams();

  // Shares the panel's environment-options cache entry, and probes visibility + the name.
  const matrixQuery = useQuery({
    queryKey: deploymentVersionKeys.matrix(pipelineId),
    queryFn: () => listPipelineEnvironmentVersions(pipelineId),
    enabled: !!pipelineId,
  });

  const loadFailure = useLoadFailure(matrixQuery);

  const pipelineName = matrixQuery.data?.[0]?.pipeline_name;

  return (
    <Page>
      <PageHeader
        docsAnchor="guide-deployment-approval"
        title={
          pipelineName
            ? t('deploygov.metrics.pipelineTitle', { name: pipelineName })
            : t('deploygov.metrics.title')
        }
        subtitle={t('deploygov.metrics.pipelineSubtitle')}
        actions={<Button onClick={() => navigate('/deployments')}>{t('common.back')}</Button>}
      />
      {matrixQuery.data && loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}
      <PageBody>
        {!matrixQuery.data && !loadFailure && <Skeleton active paragraph={{ rows: 6 }} />}
        {!matrixQuery.data && loadFailure && (
          <DetailLoadError failure={loadFailure} backTo="/deployments" />
        )}
        {matrixQuery.data && <DeploymentMetricsPanel pipelineId={pipelineId} />}
      </PageBody>
    </Page>
  );
}
