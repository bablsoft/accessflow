import { Skeleton } from 'antd';
import { useTranslation } from 'react-i18next';
import { ListState } from '@/components/common/ListState';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { useSchemaIntrospect } from '@/hooks/useSchemaIntrospect';
import { ErDiagram } from './ErDiagram';

interface ErDiagramTabProps {
  dsId: string;
}

export function ErDiagramTab({ dsId }: ErDiagramTabProps) {
  const { t } = useTranslation();
  const schemaQuery = useSchemaIntrospect(dsId);

  const failure = useLoadFailure(schemaQuery);
  const schemas = schemaQuery.data?.schemas ?? [];
  const hasForeignKeys = schemas.some((s) => s.tables.some((t) => t.foreign_keys.length > 0));

  return (
    <div className="u-p-gutter">
      <ListState
        loading={schemaQuery.isPending}
        skeleton={
          <div data-testid="er-diagram-skeleton">
            <Skeleton.Node active className="u-w-full" style={{ height: 560 }} />
            <div className="muted u-mt-3 u-text-xs">
              {t('datasources.settings.er_diagram_loading')}
            </div>
          </div>
        }
        failure={failure}
        errorTitle={t('datasources.settings.er_diagram_error')}
        empty={!hasForeignKeys}
        emptyTitle={t('datasources.settings.er_diagram_empty_title')}
        emptyDescription={t('datasources.settings.er_diagram_empty_description')}
      >
        <ErDiagram schemas={schemas} helpText={t('datasources.settings.er_diagram_help')} />
      </ListState>
    </div>
  );
}
