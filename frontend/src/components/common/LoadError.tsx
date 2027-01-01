import { Alert, Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { apiErrorMessage } from '@/utils/apiErrors';

interface LoadErrorProps {
  title: string;
  error: unknown;
  /** Shown in place of the server's own `detail`. */
  description?: string;
  onRetry: () => void;
  retrying?: boolean;
  testId?: string;
}

/** Inline block for data that failed to load: the server's own `detail`, and a Retry button. */
export function LoadError({
  title,
  error,
  description,
  onRetry,
  retrying = false,
  testId,
}: LoadErrorProps) {
  const { t } = useTranslation();
  return (
    <Alert
      type="error"
      showIcon
      data-testid={testId}
      title={title}
      description={description ?? apiErrorMessage(error, () => '')}
      action={
        <Button size="small" loading={retrying} onClick={onRetry}>
          {t('common.retry')}
        </Button>
      }
    />
  );
}
