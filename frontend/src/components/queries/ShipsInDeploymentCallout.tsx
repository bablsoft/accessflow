import { useQuery } from '@tanstack/react-query';
import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { StatusPill } from '@/components/common/StatusPill';
import { deploymentKeys, listDeploymentRequests } from '@/api/deploymentRequests';
import { useGovernanceDomains } from '@/hooks/useGovernanceDomains';
import { useAuthStore } from '@/store/authStore';
import { hasPermission } from '@/utils/permissions';

/**
 * "Ships in deployment" (#1035): the deployment requests that link this query, read through the
 * deployment list's own visibility rule. Shown only when there is something to show — an empty
 * page, a load in progress and an error (a caller without deployment visibility) all render nothing.
 */
export function ShipsInDeploymentCallout({ queryId }: { queryId: string }) {
  const { t } = useTranslation();
  const domains = useGovernanceDomains();
  const user = useAuthStore((s) => s.user);
  // The same gate the sidebar puts on /deployments.
  const enabled = domains.deployments && hasPermission(user, 'QUERY_SUBMIT_SELECT');

  const { data } = useQuery({
    queryKey: deploymentKeys.forQuery(queryId),
    queryFn: () => listDeploymentRequests({ query_request_id: queryId, size: 20 }),
    enabled,
    retry: false,
  });

  const deployments = data?.content ?? [];
  if (!enabled || deployments.length === 0) return null;

  return (
    <Alert
      showIcon
      type="info"
      data-testid="ships-in-deployment"
      title={t('queries.detail.ships_in_title', {
        count: data?.total_elements ?? deployments.length,
      })}
      description={
        <div className="u-flex u-col u-gap-2">
          {deployments.map((deployment) => (
            <div key={deployment.id} className="u-flex u-items-center u-gap-2">
              <Link to={`/deployments/${deployment.id}`}>
                {t('queries.detail.ships_in_line', {
                  pipeline: deployment.pipeline_name ?? '—',
                  environment: deployment.environment_name ?? '—',
                  version: deployment.version,
                })}
              </Link>
              <StatusPill status={deployment.status} size="sm" />
            </div>
          ))}
        </div>
      }
    />
  );
}
