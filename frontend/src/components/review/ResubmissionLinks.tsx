import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import type { ResubmissionSource } from '@/types/api';

interface ResubmissionLinksProps {
  request: { resubmission_of?: ResubmissionSource | null; resubmitted_as_id?: string | null };
  /** Path of a request of the same kind. */
  pathFor: (id: string) => string;
}

/** Links a resubmitted request to the one it replaces, and back (#1456). */
export function ResubmissionLinks({ request, pathFor }: ResubmissionLinksProps) {
  const { t } = useTranslation();
  const links = [
    { key: 'of', label: t('resubmission.link_of'), id: request.resubmission_of?.id },
    { key: 'as', label: t('resubmission.link_as'), id: request.resubmitted_as_id },
  ];
  return links.map(
    ({ key, label, id }) =>
      id && (
        <span key={key} className="u-text-sm" data-testid={`resubmission-link-${key}`}>
          <span className="muted">{label}</span>{' '}
          <Link className="mono" to={pathFor(id)}>
            {id.slice(0, 8)}
          </Link>
        </span>
      ),
  );
}
