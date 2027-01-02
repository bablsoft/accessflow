import type { ReactNode } from 'react';
import { Button } from 'antd';
import { FileSearchOutlined, HomeOutlined, LockOutlined, SearchOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { useOpenCommandPalette } from '@/components/command/CommandPaletteContext';
import { Page, PageBody } from '@/components/layout';
import { useDocumentTitle } from '@/hooks/useDocumentTitle';
import { useAuthStore } from '@/store/authStore';
import { homePathForUser } from '@/utils/homePath';
import { EmptyState } from './EmptyState';

function RouteStatusPage({ title, children }: { title: string; children: ReactNode }) {
  useDocumentTitle(title);
  return (
    <Page>
      <PageBody width="reading">
        <div role="status">{children}</div>
      </PageBody>
    </Page>
  );
}

function GoHomeButton() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const user = useAuthStore((s) => s.user);
  return (
    <Button
      type="primary"
      icon={<HomeOutlined aria-hidden />}
      onClick={() => navigate(homePathForUser(user))}
    >
      {t('route_status.go_home')}
    </Button>
  );
}

/** An address the app has no page for. Shown in place, so the address bar keeps what was typed. */
export function NotFoundPage() {
  const { t } = useTranslation();
  const openSearch = useOpenCommandPalette();
  return (
    <RouteStatusPage title={t('route_status.not_found.title')}>
      <EmptyState
        titleAs="h1"
        icon={<FileSearchOutlined />}
        title={t('route_status.not_found.title')}
        description={t('route_status.not_found.description')}
        action={
          <div className="u-flex u-wrap u-gap-2 u-justify-center">
            <GoHomeButton />
            <Button icon={<SearchOutlined aria-hidden />} onClick={openSearch}>
              {t('route_status.open_search')}
            </Button>
          </div>
        }
      />
    </RouteStatusPage>
  );
}

/**
 * A page whose guard the user does not pass. For application routes only, whose guards are in the
 * bundle anyway; an item the server hides is `ResourceNotFound`. Never names the permission.
 */
export function ForbiddenPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  return (
    <RouteStatusPage title={t('route_status.forbidden.title')}>
      <EmptyState
        titleAs="h1"
        icon={<LockOutlined />}
        title={t('route_status.forbidden.title')}
        description={t('route_status.forbidden.description')}
        action={
          <div className="u-flex u-wrap u-gap-2 u-justify-center">
            <GoHomeButton />
            {window.history.length > 1 && (
              <Button onClick={() => navigate(-1)}>{t('route_status.go_back')}</Button>
            )}
          </div>
        }
      />
    </RouteStatusPage>
  );
}

/**
 * The one answer to a 404 for an item, missing or hidden alike. Goes under the page's own
 * `PageHeader`, which holds the `h1`. `backTo` is the list the item would be in.
 */
export function ResourceNotFound({ backTo }: { backTo: string }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  return (
    <div role="status">
      <EmptyState
        titleAs="h2"
        icon={<FileSearchOutlined />}
        title={t('route_status.resource.title')}
        description={t('route_status.resource.description')}
        action={
          <Button onClick={() => navigate(backTo)}>{t('route_status.resource.back')}</Button>
        }
      />
    </div>
  );
}
