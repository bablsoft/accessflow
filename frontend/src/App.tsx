import { lazy, Suspense } from 'react';
import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { App as AntdApp } from 'antd';
import { SessionConfirmCloser } from '@/components/auth/SessionConfirmCloser';
import { SessionQueryProvider } from '@/components/auth/SessionQueryProvider';
import { AuthGuard } from '@/components/common/AuthGuard';
import { NotFoundPage } from '@/components/common/RouteStatus';
import { MessageBridgeBinder } from '@/components/common/MessageBridgeBinder';
import { NavigationBridgeBinder } from '@/components/common/NavigationBridgeBinder';
import { AppLayout } from '@/layouts/AppLayout';
import { RouteFallback } from '@/components/layout/RouteFallback';
import { LoginPage } from '@/pages/auth/LoginPage';
import { SetupPage } from '@/pages/auth/SetupPage';
const OAuthCallbackPage = lazy(() => import('@/pages/auth/OAuthCallbackPage'));
const SamlCallbackPage = lazy(() => import('@/pages/auth/SamlCallbackPage'));
const ScimConfigPage = lazy(() => import('@/pages/admin/ScimConfigPage'));
const NetworkZonesPage = lazy(() => import('@/pages/admin/NetworkZonesPage'));
const GovernanceDomainsPage = lazy(() => import('@/pages/admin/GovernanceDomainsPage'));
const GovernancePresetsPage = lazy(() => import('@/pages/admin/GovernancePresetsPage'));
const AcceptInvitePage = lazy(() => import('@/pages/auth/AcceptInvitePage'));
const ForgotPasswordPage = lazy(() => import('@/pages/auth/ForgotPasswordPage'));
const ResetPasswordPage = lazy(() => import('@/pages/auth/ResetPasswordPage'));
import { useSetupStore } from '@/store/setupStore';
import { useAuthStore } from '@/store/authStore';
import { resolveRouteGuard } from '@/utils/routeGuard';
import { homePathForUser } from '@/utils/homePath';
import { QueryEditorPage } from '@/pages/editor/QueryEditorPage';
const DashboardPage = lazy(() => import('@/pages/dashboard/DashboardPage'));
import { QueryListPage } from '@/pages/queries/QueryListPage';
import { QueryDetailPage } from '@/pages/queries/QueryDetailPage';
import { ReviewHubPage } from '@/pages/reviews/ReviewHubPage';
import {
  ApiReviewsRedirect,
  LegacyDeploymentReviewsRedirect,
} from '@/pages/reviews/legacyReviewRedirects';
import { REVIEW_HUB_PERMISSIONS } from '@/utils/reviewHubTabs';
const PushDecidePage = lazy(() => import('@/pages/reviews/PushDecidePage'));
import { RequestAccessPage } from '@/pages/access-requests/RequestAccessPage';
const MyRequestsPage = lazy(() =>
  import('@/pages/requests/MyRequestsPage').then((m) => ({ default: m.MyRequestsPage })),
);
const MyAccessPage = lazy(() =>
  import('@/pages/access-requests/MyAccessPage').then((m) => ({ default: m.MyAccessPage })),
);
import { AccessRequestsQueuePage } from '@/pages/access-requests/AccessRequestsQueuePage';
import { DatasourceListPage } from '@/pages/datasources/DatasourceListPage';
import { DatasourceSettingsPage } from '@/pages/datasources/DatasourceSettingsPage';

const DatasourceCreateWizardPage = lazy(
  () => import('@/pages/datasources/DatasourceCreateWizardPage'),
);
import { UsersPage } from '@/pages/admin/UsersPage';
import { AuditLogPage } from '@/pages/admin/AuditLogPage';
import { AiConfigListPage } from '@/pages/admin/ai-configs/AiConfigListPage';
const AiConfigCreateWizardPage = lazy(
  () => import('@/pages/admin/ai-configs/AiConfigCreateWizardPage'),
);
const AiConfigEditPage = lazy(() => import('@/pages/admin/ai-configs/AiConfigEditPage'));
const SettingsHubPage = lazy(() => import('@/pages/admin/hub/SettingsHubPage'));
const ConfigurationCheckupPage = lazy(
  () => import('@/pages/admin/checkup/ConfigurationCheckupPage'),
);
const AiAnalysesPage = lazy(() => import('@/pages/admin/AiAnalysesPage'));
const AnomaliesPage = lazy(() => import('@/pages/admin/AnomaliesPage'));
const AuditSinksPage = lazy(() => import('@/pages/admin/AuditSinksPage'));
const BreakGlassLogPage = lazy(() => import('@/pages/admin/BreakGlassLogPage'));
const DataClassificationsPage = lazy(() => import('@/pages/admin/DataClassificationsPage'));
const DatasourceHealthPage = lazy(() => import('@/pages/admin/DatasourceHealthPage'));
import { NotificationsPage } from '@/pages/admin/NotificationsPage';
import { ReviewPlansPage } from '@/pages/admin/ReviewPlansPage';
import { RoutingPoliciesPage } from '@/pages/admin/RoutingPoliciesPage';
import { SamlConfigPage } from '@/pages/admin/SamlConfigPage';
const OAuth2ConfigPage = lazy(() => import('@/pages/admin/OAuth2ConfigPage'));
const SlackConfigPage = lazy(() => import('@/pages/admin/SlackConfigPage'));
const LangfuseConfigPage = lazy(() => import('@/pages/admin/LangfuseConfigPage'));
const HelpAgentConfigPage = lazy(() => import('@/pages/admin/HelpAgentConfigPage'));
const SqlReviewRulesetsPage = lazy(() => import('@/pages/admin/SqlReviewRulesetsPage'));
const DecisionHooksPage = lazy(() => import('@/pages/admin/DecisionHooksPage'));
const GroupsListPage = lazy(() =>
  import('@/pages/admin/groups/GroupsListPage').then((m) => ({ default: m.GroupsListPage })),
);
const GroupDetailPage = lazy(() =>
  import('@/pages/admin/groups/GroupDetailPage').then((m) => ({ default: m.GroupDetailPage })),
);
const RolesPage = lazy(() =>
  import('@/pages/admin/RolesPage').then((m) => ({ default: m.RolesPage })),
);
import { LanguagesConfigPage } from '@/pages/admin/LanguagesConfigPage';
const CustomDriversPage = lazy(() => import('@/pages/admin/drivers/CustomDriversPage'));
const ConnectorsPage = lazy(() => import('@/pages/admin/connectors/ConnectorsPage'));
const OrganizationsListPage = lazy(() =>
  import('@/pages/admin/OrganizationsListPage').then((m) => ({ default: m.OrganizationsListPage })),
);
const OrganizationDetailPage = lazy(() =>
  import('@/pages/admin/OrganizationDetailPage').then((m) => ({ default: m.OrganizationDetailPage })),
);
const JobsPage = lazy(() =>
  import('@/pages/admin/JobsPage').then((m) => ({ default: m.JobsPage })),
);
const AuditorDashboardPage = lazy(() => import('@/pages/admin/AuditorDashboardPage'));
const OverProvisionedAccessPage = lazy(
  () => import('@/pages/admin/access/OverProvisionedAccessPage'),
);
const PrivilegedAccessPage = lazy(() => import('@/pages/admin/access/PrivilegedAccessPage'));
const AccessSimulationPage = lazy(() => import('@/pages/admin/access/AccessSimulationPage'));
const CampaignListPage = lazy(() => import('@/pages/admin/attestation/CampaignListPage'));
const CampaignDetailPage = lazy(() => import('@/pages/admin/attestation/CampaignDetailPage'));
const LifecyclePoliciesListPage = lazy(
  () => import('@/pages/admin/lifecycle/LifecyclePoliciesListPage'),
);
const ErasureReviewQueuePage = lazy(
  () => import('@/pages/admin/lifecycle/ErasureReviewQueuePage'),
);
const ErasureSubmitPage = lazy(() => import('@/pages/lifecycle/ErasureSubmitPage'));
const AttestationWorklistPage = lazy(() => import('@/pages/reviews/AttestationWorklistPage'));
const ApiConnectorsListPage = lazy(() => import('@/pages/apigov/ApiConnectorsListPage'));
const ApiConnectorSettingsPage = lazy(() => import('@/pages/apigov/ApiConnectorSettingsPage'));
const ApiEditorPage = lazy(() => import('@/pages/apigov/ApiEditorPage'));
const ApiCallTemplatesPage = lazy(() => import('@/pages/apigov/ApiCallTemplatesPage'));
const ApiRequestsListPage = lazy(() => import('@/pages/apigov/ApiRequestsListPage'));
const ApiRequestDetailPage = lazy(() => import('@/pages/apigov/ApiRequestDetailPage'));
const RequestGroupListPage = lazy(() => import('@/pages/requestGroups/RequestGroupListPage'));
const GroupBuilderPage = lazy(() => import('@/pages/requestGroups/GroupBuilderPage'));
const RequestGroupDetailPage = lazy(() => import('@/pages/requestGroups/RequestGroupDetailPage'));
const SchemaChangeSetListPage = lazy(() => import('@/pages/schemaChange/SchemaChangeSetListPage'));
const SchemaChangeSetDetailPage = lazy(
  () => import('@/pages/schemaChange/SchemaChangeSetDetailPage'),
);
const SchemaDriftPage = lazy(() => import('@/pages/schemaChange/SchemaDriftPage'));
const RequestGroupReviewQueuePage = lazy(
  () => import('@/pages/requestGroups/RequestGroupReviewQueuePage'),
);
const DeploymentListPage = lazy(() => import('@/pages/deployments/DeploymentListPage'));
const DeploymentDetailPage = lazy(() => import('@/pages/deployments/DeploymentDetailPage'));
const DeploymentVersionsPage = lazy(() => import('@/pages/deployments/DeploymentVersionsPage'));
const PipelineVersionsPage = lazy(() => import('@/pages/deployments/PipelineVersionsPage'));
const DeploymentMetricsPage = lazy(() => import('@/pages/deployments/DeploymentMetricsPage'));
const PipelineMetricsPage = lazy(() => import('@/pages/deployments/PipelineMetricsPage'));
const ServiceAccountsPage = lazy(() =>
  import('@/pages/admin/service-accounts/ServiceAccountsPage').then((m) => ({
    default: m.ServiceAccountsPage,
  })),
);
const ServiceAccountSettingsPage = lazy(() =>
  import('@/pages/admin/service-accounts/ServiceAccountSettingsPage').then((m) => ({
    default: m.ServiceAccountSettingsPage,
  })),
);
const DeploymentPipelinesPage = lazy(() =>
  import('@/pages/admin/deployments/DeploymentPipelinesPage').then((m) => ({
    default: m.DeploymentPipelinesPage,
  })),
);
const DeploymentPipelineSettingsPage = lazy(() =>
  import('@/pages/admin/deployments/DeploymentPipelineSettingsPage').then((m) => ({
    default: m.DeploymentPipelineSettingsPage,
  })),
);
import { ProfilePage } from '@/pages/profile/ProfilePage';

export function App() {
  const setupRequired = useSetupStore((s) => s.setupRequired);
  const user = useAuthStore((s) => s.user);
  const location = useLocation();

  const guard = resolveRouteGuard({
    setupRequired,
    user,
    pathname: location.pathname,
  });
  if (guard.type === 'navigate') {
    return <Navigate to={guard.to} replace />;
  }

  const home = homePathForUser(user);

  return (
    <AntdApp>
      <MessageBridgeBinder />
      <NavigationBridgeBinder />
      <SessionConfirmCloser />
      <Routes>
        <Route path="/setup" element={<SetupPage />} />
        <Route path="/login" element={<LoginPage />} />
        <Route
          path="/invite/:token"
          element={
            <Suspense fallback={<RouteFallback />}>
              <AcceptInvitePage />
            </Suspense>
          }
        />
        <Route
          path="/forgot-password"
          element={
            <Suspense fallback={<RouteFallback />}>
              <ForgotPasswordPage />
            </Suspense>
          }
        />
        <Route
          path="/reset-password/:token"
          element={
            <Suspense fallback={<RouteFallback />}>
              <ResetPasswordPage />
            </Suspense>
          }
        />
        <Route
          path="/auth/oauth/callback"
          element={
            <Suspense fallback={<RouteFallback />}>
              <OAuthCallbackPage />
            </Suspense>
          }
        />
        <Route
          path="/auth/saml/callback"
          element={
            <Suspense fallback={<RouteFallback />}>
              <SamlCallbackPage />
            </Suspense>
          }
        />
        <Route
          element={
            <AuthGuard>
              <SessionQueryProvider>
                <AppLayout />
              </SessionQueryProvider>
            </AuthGuard>
          }
        >
          <Route path="/" element={<Navigate to={home} replace />} />
          <Route path="/profile" element={<ProfilePage />} />
          <Route
            path="/dashboard"
            element={
              <Suspense fallback={<RouteFallback />}>
                <DashboardPage />
              </Suspense>
            }
          />
          {/* No permission guard: the hub lists only what the user's own menu offers. */}
          <Route
            path="/admin"
            element={
              <Suspense fallback={<RouteFallback />}>
                <SettingsHubPage />
              </Suspense>
            }
          />
          <Route path="/editor" element={<QueryEditorPage />} />
          <Route
            path="/api-editor"
            element={
              <Suspense fallback={<RouteFallback />}>
                <ApiEditorPage />
              </Suspense>
            }
          />
          <Route
            path="/api-call-templates"
            element={
              <Suspense fallback={<RouteFallback />}>
                <ApiCallTemplatesPage />
              </Suspense>
            }
          />
          <Route
            path="/api-requests"
            element={
              <Suspense fallback={<RouteFallback />}>
                <ApiRequestsListPage />
              </Suspense>
            }
          />
          <Route
            path="/api-requests/:id"
            element={
              <Suspense fallback={<RouteFallback />}>
                <ApiRequestDetailPage />
              </Suspense>
            }
          />
          {/* Pre-#772 queue URL — kept for notifications, bookmarks and docs deep links. */}
          <Route path="/api-reviews" element={<ApiReviewsRedirect />} />
          <Route
            path="/deployments"
            element={
              <Suspense fallback={<RouteFallback />}>
                <DeploymentListPage />
              </Suspense>
            }
          />
          <Route
            path="/deployments/:id"
            element={
              <Suspense fallback={<RouteFallback />}>
                <DeploymentDetailPage />
              </Suspense>
            }
          />
          {/* Pre-#772 queue URL — `?tab=rollbacks` maps onto the hub's Rollbacks tab. */}
          <Route path="/deployment-reviews" element={<LegacyDeploymentReviewsRedirect />} />
          <Route
            path="/deployment-versions"
            element={
              <AuthGuard
                requirePermission={[
                  'DEPLOYMENT_PIPELINE_MANAGE',
                  'DEPLOYMENT_REVIEW',
                  'QUERY_ADMIN',
                ]}
              >
                <Suspense fallback={<RouteFallback />}>
                  <DeploymentVersionsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          {/* No permission guard: the server answers 404-never-403 on this pipeline, which is what
              lets a can_trigger-only user reach their own pipeline's matrix. */}
          <Route
            path="/deployment-versions/:pipelineId"
            element={
              <Suspense fallback={<RouteFallback />}>
                <PipelineVersionsPage />
              </Suspense>
            }
          />
          <Route
            path="/deployment-metrics"
            element={
              <AuthGuard
                requirePermission={[
                  'DEPLOYMENT_PIPELINE_MANAGE',
                  'DEPLOYMENT_REVIEW',
                  'QUERY_ADMIN',
                ]}
              >
                <Suspense fallback={<RouteFallback />}>
                  <DeploymentMetricsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          {/* Unguarded for the same reason as /deployment-versions/:pipelineId (#987). */}
          <Route
            path="/deployment-metrics/:pipelineId"
            element={
              <Suspense fallback={<RouteFallback />}>
                <PipelineMetricsPage />
              </Suspense>
            }
          />
          <Route
            path="/admin/deployment-pipelines"
            element={
              <AuthGuard requirePermission={'DEPLOYMENT_PIPELINE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <DeploymentPipelinesPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/deployment-pipelines/:id"
            element={
              <AuthGuard requirePermission={'DEPLOYMENT_PIPELINE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <DeploymentPipelineSettingsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/api-connectors"
            element={
              <AuthGuard requirePermission={'API_CONNECTOR_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <ApiConnectorsListPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/api-connectors/:id/settings"
            element={
              <AuthGuard requirePermission={'API_CONNECTOR_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <ApiConnectorSettingsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/request-groups"
            element={
              <Suspense fallback={<RouteFallback />}>
                <RequestGroupListPage />
              </Suspense>
            }
          />
          <Route
            path="/request-groups/new"
            element={
              <Suspense fallback={<RouteFallback />}>
                <GroupBuilderPage />
              </Suspense>
            }
          />
          <Route
            path="/request-groups/:id/edit"
            element={
              <Suspense fallback={<RouteFallback />}>
                <GroupBuilderPage />
              </Suspense>
            }
          />
          <Route
            path="/request-groups/reviews"
            element={
              <AuthGuard requirePermission={'QUERY_REVIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <RequestGroupReviewQueuePage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/request-groups/:id"
            element={
              <Suspense fallback={<RouteFallback />}>
                <RequestGroupDetailPage />
              </Suspense>
            }
          />
          <Route
            path="/schema-change-sets"
            element={
              <AuthGuard requirePermission={'SCHEMA_CHANGE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <SchemaChangeSetListPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/schema-change-sets/:id"
            element={
              <AuthGuard requirePermission={'SCHEMA_CHANGE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <SchemaChangeSetDetailPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/schema-drift"
            element={
              <AuthGuard requirePermission={'SCHEMA_CHANGE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <SchemaDriftPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/my-access"
            element={
              <Suspense fallback={<RouteFallback />}>
                <MyAccessPage />
              </Suspense>
            }
          />
          <Route path="/access-requests" element={<RequestAccessPage />} />
          <Route
            path="/my-requests"
            element={
              <Suspense fallback={<RouteFallback />}>
                <MyRequestsPage />
              </Suspense>
            }
          />
          <Route path="/queries" element={<QueryListPage />} />
          <Route path="/queries/:id" element={<QueryDetailPage />} />
          <Route
            path="/reviews"
            element={
              <AuthGuard requirePermission={REVIEW_HUB_PERMISSIONS}>
                <ReviewHubPage />
              </AuthGuard>
            }
          />
          <Route
            path="/reviews/:id/decide"
            element={
              <AuthGuard requirePermission={'QUERY_REVIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <PushDecidePage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/reviews/attestations"
            element={
              <AuthGuard requirePermission={'ATTESTATION_REVIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <AttestationWorklistPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/access-requests"
            element={
              <AuthGuard requirePermission={'ACCESS_REQUEST_REVIEW'}>
                <AccessRequestsQueuePage />
              </AuthGuard>
            }
          />
          <Route
            path="/datasources"
            element={
              <AuthGuard requirePermission={'DATASOURCE_MANAGE'}>
                <DatasourceListPage />
              </AuthGuard>
            }
          />
          <Route
            path="/datasources/new"
            element={
              <AuthGuard requirePermission={'DATASOURCE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <DatasourceCreateWizardPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/datasources/:id/settings"
            element={
              <AuthGuard requirePermission={'DATASOURCE_MANAGE'}>
                <DatasourceSettingsPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/users"
            element={
              <AuthGuard requirePermission={'USER_MANAGE'}>
                <UsersPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/data-classifications"
            element={
              <AuthGuard requirePermission={'DATA_CLASSIFICATION_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <DataClassificationsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/groups"
            element={
              <AuthGuard requirePermission={'GROUP_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <GroupsListPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/groups/:id"
            element={
              <AuthGuard requirePermission={'GROUP_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <GroupDetailPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/roles"
            element={
              <AuthGuard requirePermission={'ROLE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <RolesPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/service-accounts"
            element={
              <AuthGuard requirePermission={'SERVICE_ACCOUNT_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <ServiceAccountsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/service-accounts/:id"
            element={
              <AuthGuard requirePermission={'SERVICE_ACCOUNT_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <ServiceAccountSettingsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/review-plans"
            element={
              <AuthGuard requirePermission={'REVIEW_PLAN_MANAGE'}>
                <ReviewPlansPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/routing-policies"
            element={
              <AuthGuard requirePermission={'ROUTING_POLICY_MANAGE'}>
                <RoutingPoliciesPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/decision-hooks"
            element={
              <AuthGuard requirePermission={'ROUTING_POLICY_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <DecisionHooksPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/sql-review"
            element={
              <AuthGuard requirePermission={'SQL_REVIEW_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <SqlReviewRulesetsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/attestation"
            element={
              <AuthGuard requirePermission={'ATTESTATION_CAMPAIGN_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <CampaignListPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/attestation/:id"
            element={
              <AuthGuard requirePermission={'ATTESTATION_CAMPAIGN_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <CampaignDetailPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/lifecycle/policies"
            element={
              <AuthGuard requirePermission={'RETENTION_POLICY_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <LifecyclePoliciesListPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/lifecycle/erasure-reviews"
            element={
              <AuthGuard requirePermission={'ERASURE_REVIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <ErasureReviewQueuePage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/lifecycle/erasure"
            element={
              <Suspense fallback={<RouteFallback />}>
                <ErasureSubmitPage />
              </Suspense>
            }
          />
          <Route
            path="/admin/audit-log"
            element={
              <AuthGuard requirePermission={'AUDIT_LOG_VIEW'}>
                <AuditLogPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/over-provisioned-access"
            element={
              <AuthGuard requirePermission={'ACCESS_USAGE_REPORT_VIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <OverProvisionedAccessPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/privileged-access"
            element={
              <AuthGuard
                requirePermission={['DATASOURCE_PERMISSION_MANAGE', 'ACCESS_USAGE_REPORT_VIEW']}
              >
                <Suspense fallback={<RouteFallback />}>
                  <PrivilegedAccessPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/access-simulations"
            element={
              <AuthGuard
                requirePermission={['DATASOURCE_PERMISSION_MANAGE', 'ACCESS_USAGE_REPORT_VIEW']}
              >
                <Suspense fallback={<RouteFallback />}>
                  <AccessSimulationPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/auditor"
            element={
              <AuthGuard requirePermission={'COMPLIANCE_REPORT_VIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <AuditorDashboardPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/ai-configs"
            element={
              <AuthGuard requirePermission={'AI_MANAGE'}>
                <AiConfigListPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/ai-configs/new"
            element={
              <AuthGuard requirePermission={'AI_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <AiConfigCreateWizardPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/ai-configs/:id"
            element={
              <AuthGuard requirePermission={'AI_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <AiConfigEditPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/ai-analyses"
            element={
              <AuthGuard requirePermission={'AI_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <AiAnalysesPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/datasource-health"
            element={
              <AuthGuard requirePermission={'DATASOURCE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <DatasourceHealthPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/anomalies"
            element={
              <AuthGuard requirePermission={'ANOMALY_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <AnomaliesPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/break-glass"
            element={
              <AuthGuard requirePermission={'BREAK_GLASS_VIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <BreakGlassLogPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/notifications"
            element={
              <AuthGuard requirePermission={'NOTIFICATION_CHANNEL_MANAGE'}>
                <NotificationsPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/audit-sinks"
            element={
              <AuthGuard requirePermission={'AUDIT_SINK_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <AuditSinksPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/languages"
            element={
              <AuthGuard requirePermission={'LOCALIZATION_CONFIGURE'}>
                <LanguagesConfigPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/checkup"
            element={
              <AuthGuard requirePermission={'SETUP_PROGRESS_VIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <ConfigurationCheckupPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/governance-domains"
            element={
              <AuthGuard requirePermission={'SETUP_PROGRESS_VIEW'}>
                <Suspense fallback={<RouteFallback />}>
                  <GovernanceDomainsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/governance-presets"
            element={
              <AuthGuard requirePermission={'REVIEW_PLAN_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <GovernancePresetsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/drivers"
            element={
              <AuthGuard requirePermission={'DATASOURCE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <CustomDriversPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/connectors"
            element={
              <AuthGuard requirePermission={'DATASOURCE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <ConnectorsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/saml"
            element={
              <AuthGuard requirePermission={'SSO_CONFIGURE'}>
                <SamlConfigPage />
              </AuthGuard>
            }
          />
          <Route
            path="/admin/scim"
            element={
              <AuthGuard requirePermission={'SSO_CONFIGURE'}>
                <Suspense fallback={<RouteFallback />}>
                  <ScimConfigPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/network-zones"
            element={
              <AuthGuard requirePermission={'NETWORK_ZONE_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <NetworkZonesPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/oauth2"
            element={
              <AuthGuard requirePermission={'SSO_CONFIGURE'}>
                <Suspense fallback={<RouteFallback />}>
                  <OAuth2ConfigPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/slack"
            element={
              <AuthGuard requirePermission={'NOTIFICATION_CHANNEL_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <SlackConfigPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/langfuse"
            element={
              <AuthGuard requirePermission={'AI_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <LangfuseConfigPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/help-agent"
            element={
              <AuthGuard requirePermission={'AI_MANAGE'}>
                <Suspense fallback={<RouteFallback />}>
                  <HelpAgentConfigPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/organizations"
            element={
              <AuthGuard requirePlatformAdmin>
                <Suspense fallback={<RouteFallback />}>
                  <OrganizationsListPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/organizations/:id"
            element={
              <AuthGuard requirePlatformAdmin>
                <Suspense fallback={<RouteFallback />}>
                  <OrganizationDetailPage />
                </Suspense>
              </AuthGuard>
            }
          />
          <Route
            path="/admin/jobs"
            element={
              <AuthGuard requirePlatformAdmin>
                <Suspense fallback={<RouteFallback />}>
                  <JobsPage />
                </Suspense>
              </AuthGuard>
            }
          />
          {/* Inside the guard, so an unknown path shows the app shell, or /login when signed out. */}
          <Route path="*" element={<NotFoundPage />} />
        </Route>
      </Routes>
    </AntdApp>
  );
}
