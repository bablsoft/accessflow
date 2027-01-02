import { App, Button, Form, Skeleton, Switch } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '@/hooks/useDocumentTitle';
import { Page, PageBody, Section } from '@/components/layout';
import { PageHeader } from '@/components/common/PageHeader';
import { EmptyState } from '@/components/common/EmptyState';
import {
  getGovernanceDomains,
  governanceDomainKeys,
  setupProgressKeys,
  updateGovernanceDomains,
} from '@/api/admin';
import { useAuthStore } from '@/store/authStore';
import { adminErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { GovernanceDomainsConfig } from '@/types/api';

/**
 * The two governance-domain switches (#926) an organization admin can flip for their own tenant —
 * previously reachable only through the platform-admin organization page — plus the two
 * self-service surfaces (Request access, Request erasure) filtered the same way. Turning one off
 * hides its navigation, review tabs and dashboard widgets; it revokes nothing, and every route
 * and deep link keeps working for anyone who still holds the permission.
 */
export function GovernanceDomainsPage() {
  const { t } = useTranslation();
  // Also while there is nothing but a message to show, and so no `PageHeader`.
  useDocumentTitle(t('admin.governance_domains.title'));
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const patchUser = useAuthStore((s) => s.patchUser);

  const domainsQuery = useQuery({
    queryKey: governanceDomainKeys.current(),
    queryFn: getGovernanceDomains,
  });

  const saveMutation = useMutation({
    mutationFn: (input: GovernanceDomainsConfig) => updateGovernanceDomains(input),
    onSuccess: (saved) => {
      queryClient.setQueryData(governanceDomainKeys.current(), saved);
      void queryClient.invalidateQueries({ queryKey: setupProgressKeys.all });
      // The session payload only refreshes on token refresh, so push the new values into the
      // cached user: the sidebar, review tabs and dashboard react on this render.
      patchUser({
        governs_apis: saved.governs_apis,
        governs_deployments: saved.governs_deployments,
        offers_access_requests: saved.offers_access_requests,
        offers_erasure_requests: saved.offers_erasure_requests,
      });
      message.success(t('admin.governance_domains.save_success'));
    },
    onError: (err) => showApiError(message, err, adminErrorMessage),
  });

  if (domainsQuery.isError) {
    return (
      <EmptyState
        title={t('admin.governance_domains.load_error')}
        description={adminErrorMessage(domainsQuery.error)}
      />
    );
  }
  if (domainsQuery.isLoading || !domainsQuery.data) {
    return (
      <div className="u-p-gutter">
        <Skeleton active paragraph={{ rows: 4 }} />
      </div>
    );
  }

  return (
    <Page>
      <PageHeader
        title={t('admin.governance_domains.title')}
        subtitle={t('admin.governance_domains.subtitle')}
      />
      <PageBody>
        <Form<GovernanceDomainsConfig>
          layout="horizontal"
          onFinish={(values) => saveMutation.mutate(values)}
          initialValues={domainsQuery.data}
          style={{ maxWidth: 640 }}
        >
          <Section
            title={t('admin.governance_domains.section_domains')}
            description={t('admin.governance_domains.description')}
          >
            <Form.Item
              name="governs_apis"
              valuePropName="checked"
              label={t('admin.governance_domains.label_apis')}
              extra={t('admin.governance_domains.help_apis')}
            >
              <Switch aria-label={t('admin.governance_domains.label_apis')} />
            </Form.Item>
            <Form.Item
              name="governs_deployments"
              valuePropName="checked"
              label={t('admin.governance_domains.label_deployments')}
              extra={t('admin.governance_domains.help_deployments')}
            >
              <Switch aria-label={t('admin.governance_domains.label_deployments')} />
            </Form.Item>
          </Section>
          <Section
            title={t('admin.governance_domains.section_self_service')}
            description={t('admin.governance_domains.self_service_description')}
          >
            <Form.Item
              name="offers_access_requests"
              valuePropName="checked"
              label={t('admin.governance_domains.label_access_requests')}
              extra={t('admin.governance_domains.help_access_requests')}
            >
              <Switch aria-label={t('admin.governance_domains.label_access_requests')} />
            </Form.Item>
            <Form.Item
              name="offers_erasure_requests"
              valuePropName="checked"
              label={t('admin.governance_domains.label_erasure_requests')}
              extra={t('admin.governance_domains.help_erasure_requests')}
            >
              <Switch aria-label={t('admin.governance_domains.label_erasure_requests')} />
            </Form.Item>
          </Section>
          <div className="u-pt-4 u-border-t">
            <Button type="primary" htmlType="submit" loading={saveMutation.isPending}>
              {t('admin.governance_domains.save_button')}
            </Button>
          </div>
        </Form>
      </PageBody>
    </Page>
  );
}

export default GovernanceDomainsPage;
