import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';

/** Marks a group that every newly created person joins (#1490). */
export function DefaultGroupTag() {
  const { t } = useTranslation();
  return (
    <StatusTag tone="info" size="sm" data-testid="default-group-tag">
      {t('admin.groups.default_label')}
    </StatusTag>
  );
}
