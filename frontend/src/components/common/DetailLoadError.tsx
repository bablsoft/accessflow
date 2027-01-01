import { Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { Page, PageBody } from '@/components/layout';
import type { DocsAnchor } from '@/config/docs';
import type { LoadFailure } from '@/hooks/useLoadFailure';
import { isNotFoundError } from '@/utils/loadState';
import { LoadError } from './LoadError';
import { PageHeader } from './PageHeader';
import { ResourceNotFound } from './RouteStatus';

interface DetailLoadErrorProps {
  failure: LoadFailure;
  /** The list the item would be in. */
  backTo: string;
}

/**
 * The body of a detail page whose item could not be read: a 404 is "not found", anything else is
 * the server's message with Retry.
 */
export function DetailLoadError({ failure, backTo }: DetailLoadErrorProps) {
  const { t } = useTranslation();
  if (isNotFoundError(failure.error)) return <ResourceNotFound backTo={backTo} />;
  return (
    <LoadError
      title={t('route_status.load_error')}
      error={failure.error}
      retrying={failure.retrying}
      onRetry={failure.retry}
    />
  );
}

interface DetailRefreshErrorProps {
  failure: LoadFailure;
  /** Names what failed, where it is only a part of the page. */
  title?: string;
}

/**
 * Above the content of a detail page whose item was read before, when reading it again failed: the
 * content stays, and this says that it may be out of date.
 */
export function DetailRefreshError({ failure, title }: DetailRefreshErrorProps) {
  const { t } = useTranslation();
  return (
    <LoadError
      title={title ?? t('route_status.refresh_error')}
      description={
        isNotFoundError(failure.error) ? t('route_status.resource.description') : undefined
      }
      error={failure.error}
      retrying={failure.retrying}
      onRetry={failure.retry}
    />
  );
}

interface DetailLoadErrorPageProps extends DetailLoadErrorProps {
  /** The name of the section, as the item's own name is not known. */
  title: string;
  docsAnchor?: DocsAnchor;
}

/** `DetailLoadError` as a whole page, for a page whose own header needs the item. */
export function DetailLoadErrorPage({ title, docsAnchor, ...error }: DetailLoadErrorPageProps) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  return (
    <Page>
      <PageHeader
        title={title}
        docsAnchor={docsAnchor}
        actions={<Button onClick={() => navigate(error.backTo)}>{t('common.back')}</Button>}
      />
      <PageBody>
        <DetailLoadError {...error} />
      </PageBody>
    </Page>
  );
}
