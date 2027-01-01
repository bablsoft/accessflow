import { Button, Skeleton } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Page, PageBody } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadError } from '@/components/common/DetailLoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { PipelineVersionsTab } from '@/components/deployments/PipelineVersionsTab';
import {
  deploymentVersionKeys,
  listPipelineEnvironmentVersions,
} from '@/api/deploymentVersions';

/**
 * The per-pipeline version matrix as a standalone route.
 *
 * Deliberately carries no permission guard: the server answers `404` rather than `403` for a
 * pipeline the caller may not see, which is what lets a `can_trigger`-only user — who has no
 * access to the admin settings page — reach the matrix for their own pipelines.
 */
export default function PipelineVersionsPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pipelineId = '' } = useParams();

  // Probes visibility so a 404 renders an honest empty state instead of an empty table.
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
            ? t('deploygov.versions.pipelineTitle', { name: pipelineName })
            : t('deploygov.versions.title')
        }
        subtitle={t('deploygov.versions.pipelineSubtitle')}
        actions={<Button onClick={() => navigate('/deployments')}>{t('common.back')}</Button>}
      />
      <PageBody>
        {!matrixQuery.data && !loadFailure && <Skeleton active paragraph={{ rows: 6 }} />}
        {!matrixQuery.data && loadFailure && (
          <DetailLoadError failure={loadFailure} backTo="/deployments" />
        )}
        {matrixQuery.data && <PipelineVersionsTab pipelineId={pipelineId} />}
      </PageBody>
    </Page>
  );
}
