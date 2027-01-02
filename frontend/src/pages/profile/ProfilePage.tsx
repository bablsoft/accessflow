import { Alert, Card, Skeleton, Space } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Page, PageBody } from '@/components/layout';
import { getCurrentUser, meKeys } from '@/api/me';
import { PageHeader } from '@/components/common/PageHeader';
import { TraceIdFooter } from '@/components/common/TraceIdFooter';
import { apiErrorMessage, apiErrorTraceId } from '@/utils/apiErrors';
import { DisplayNameForm } from './sections/DisplayNameForm';
import { ChangePasswordForm } from './sections/ChangePasswordForm';
import { TwoFactorSection } from './sections/TwoFactorSection';
import { ApiKeysSection } from './sections/ApiKeysSection';
import { ReviewDelegationSection } from './sections/ReviewDelegationSection';
import { SlackLinkSection } from './sections/SlackLinkSection';
import { NotificationPreferencesSection } from './sections/NotificationPreferencesSection';

export function ProfilePage() {
  const { t } = useTranslation();
  const { data: profile, isLoading, error } = useQuery({
    queryKey: meKeys.current,
    queryFn: getCurrentUser,
  });

  const isExternal =
    profile?.auth_provider === 'SAML' ||
    profile?.auth_provider === 'OAUTH2' ||
    profile?.auth_provider === 'SCIM';
  const externalPasswordMessage =
    profile?.auth_provider === 'OAUTH2'
      ? t('profile.password.oauth2_disabled')
      : profile?.auth_provider === 'SCIM'
        ? t('profile.password.scim_disabled')
        : t('profile.password.saml_disabled');
  const externalTotpMessage =
    profile?.auth_provider === 'OAUTH2'
      ? t('profile.totp.oauth2_disabled')
      : profile?.auth_provider === 'SCIM'
        ? t('profile.totp.scim_disabled')
        : t('profile.totp.saml_disabled');

  return (
    <Page>
      <PageHeader title={t('profile.title')} subtitle={t('profile.subtitle')} />
      <PageBody>
        <div className="u-mx-auto u-max-w-form">
          <Space orientation="vertical" size="large" className="u-w-full">
            {error && (() => {
              const traceId = apiErrorTraceId(error);
              return (
                <Alert
                  type="error"
                  title={apiErrorMessage(error, () => t('route_status.load_error'))}
                  description={traceId ? <TraceIdFooter traceId={traceId} /> : undefined}
                  showIcon
                />
              );
            })()}

            <Card title={t('profile.display_name.title')}>
              {isLoading || !profile ? <Skeleton active /> : <DisplayNameForm profile={profile} />}
            </Card>

            <Card title={t('profile.password.title')}>
              {isLoading || !profile ? (
                <Skeleton active />
              ) : isExternal ? (
                <Alert type="info" title={externalPasswordMessage} showIcon />
              ) : (
                <ChangePasswordForm />
              )}
            </Card>

            <Card title={t('profile.totp.title')}>
              {isLoading || !profile ? (
                <Skeleton active />
              ) : isExternal ? (
                <Alert type="info" title={externalTotpMessage} showIcon />
              ) : (
                <TwoFactorSection profile={profile} />
              )}
            </Card>

            <Card title={t('profile.delegation.title')}>
              {isLoading || !profile ? <Skeleton active /> : <ReviewDelegationSection />}
            </Card>

            <Card title={t('profile.api_keys.title')}>
              {isLoading || !profile ? <Skeleton active /> : <ApiKeysSection />}
            </Card>

            <Card title={t('profile.slack.title')}>
              {isLoading || !profile ? <Skeleton active /> : <SlackLinkSection />}
            </Card>

            <Card title={t('profile.notifications.title')}>
              {isLoading || !profile ? <Skeleton active /> : <NotificationPreferencesSection />}
            </Card>
          </Space>
        </div>
      </PageBody>
    </Page>
  );
}
