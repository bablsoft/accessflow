import { useId, useState } from 'react';
import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useSchemaIntrospect } from '@/hooks/useSchemaIntrospect';
import { dbTypeLabel } from '@/utils/enumLabels';
import { DatasourceSelect } from '@/components/datasources/DatasourceSelect';
import { SchemaObjectTree } from '@/components/datasources/SchemaObjectTree';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { SampleDataDrawer } from '@/components/datasources/SampleDataDrawer';
import { buildRequestAccessUrl } from '@/pages/access-requests/accessRequestPrefill';
import type { Datasource } from '@/types/api';

interface SchemaTreeProps {
  ds: Datasource;
  datasources: Datasource[];
  onChangeDs: (id: string) => void;
  /** Offer the link to the access request form. Off where leaving would drop unsaved work. */
  showRequestAccess?: boolean;
}

export function SchemaTree({ ds, datasources, onChangeDs, showRequestAccess }: SchemaTreeProps) {
  const { t } = useTranslation();
  const [preview, setPreview] = useState<{ schema: string; table: string } | null>(null);
  const schemaQuery = useSchemaIntrospect(ds.id);
  const pickerId = useId();

  return (
    <div
      {...tourAnchor('editor-schema')}
      className="u-flex u-col u-bg-sunken u-overflow-hidden" style={{ borderRight: '1px solid var(--border)' }}
    >
      <div className="u-p-3 u-border-b">
        <label
          htmlFor={pickerId}
          className="muted u-block u-text-xs u-fw-500 u-mb-1"
        >
          {t('editor.datasource_label')}
        </label>
        <DatasourceSelect
          id={pickerId}
          size="small"
          className="u-w-full"
          value={ds.id}
          onChange={onChangeDs}
          datasources={datasources}
        />
        <div
          className="mono muted u-text-2xs u-mt-2 u-flex u-items-center u-gap-2"
        >
          <span
            className="u-rounded-full u-shrink-0" style={{ width: 6, height: 6, background: 'var(--risk-low)' }}
          />
          <span
            className="u-min-w-0 u-overflow-hidden u-ellipsis u-nowrap"
            title={`${dbTypeLabel(t, ds.db_type)} · ${ds.host}:${ds.port}`}
          >
            {dbTypeLabel(t, ds.db_type)} · {ds.host}:{ds.port}
          </span>
        </div>
      </div>
      {schemaQuery.isLoading && (
        <div className="muted u-text-2xs u-py-2 u-px-3">
          {t('datasources.settings.schema_loading')}
        </div>
      )}
      {schemaQuery.isError && (
        <div
          className="muted u-text-2xs u-py-2 u-px-3 u-fg-risk-high"
        >
          {t('datasources.settings.schema_error')}
        </div>
      )}
      {schemaQuery.data && (
        <div className="u-flex-1 u-min-h-0">
          <SchemaObjectTree
            schemas={schemaQuery.data.schemas}
            selected={preview}
            onPreview={(schema, table) => setPreview({ schema, table })}
          />
        </div>
      )}
      {showRequestAccess && (
        // The tree lists only what the caller's grant covers, so a table can simply be absent.
        <div className="u-text-2xs u-py-2 u-px-3 u-border-t">
          <Link to={buildRequestAccessUrl({ datasource_id: ds.id, reason: 'browse' })}>
            {t('editor.schema_request_access')}
          </Link>
        </div>
      )}
      <SampleDataDrawer datasourceId={ds.id} target={preview} onClose={() => setPreview(null)} />
    </div>
  );
}
