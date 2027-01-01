import { useId } from 'react';
import { Button, Checkbox, Drawer, Select, Space } from 'antd';
import {
  ExperimentOutlined,
  LoadingOutlined,
  BookOutlined,
  SaveOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DatasourceSelect } from '@/components/datasources/DatasourceSelect';
import { QueryAuthoringPanel } from '@/components/editor/QueryAuthoringPanel';
import { useQueryAuthoring } from '@/components/editor/useQueryAuthoring';
import { ApiAuthoringPanel } from '@/components/apigov/ApiAuthoringPanel';
import { useApiAuthoring } from '@/components/apigov/useApiAuthoring';
import type { ApiConnector, Datasource } from '@/types/api';
import { targetKindLabel } from '@/utils/enumLabels';
import type { DraftMember } from './groupBuilder';

interface GroupMemberEditDrawerProps {
  /** The member being edited; null keeps the drawer closed. */
  member: DraftMember | null;
  index: number;
  /** Active-only datasources (the builder filters). */
  datasources: Datasource[];
  connectors: ApiConnector[];
  /** Live updates — the summary card stays in sync while the drawer is open. */
  onChange: (next: DraftMember) => void;
  onClose: () => void;
}

/**
 * Full-parity authoring drawer for one group step (#559): QUERY members get the standalone Query
 * Editor surface (schema tree + autocomplete, syntax toggle, format, AI analyze, dry-run,
 * text-to-SQL, templates); API_CALL members get the API Editor surface (operation picker, request
 * composer, AI analyze, text-to-API). The drawer's AI analysis is a transient preview — persisted
 * member risk still comes from the server-side analyses at submission.
 */
export function GroupMemberEditDrawer({
  member,
  index,
  datasources,
  connectors,
  onChange,
  onClose,
}: GroupMemberEditDrawerProps) {
  return (
    <Drawer
      open={member != null}
      onClose={onClose}
      size="min(1080px, 100vw)"
      destroyOnHidden
      title={member ? <DrawerTitle member={member} index={index} /> : null}
    >
      <div data-testid="group-member-edit-drawer">
        {member?.targetKind === 'QUERY' && (
          <QueryMemberEditor
            member={member}
            datasources={datasources}
            onChange={onChange}
            onClose={onClose}
          />
        )}
        {member?.targetKind === 'API_CALL' && (
          <ApiMemberEditor
            member={member}
            connectors={connectors}
            onChange={onChange}
            onClose={onClose}
          />
        )}
      </div>
    </Drawer>
  );
}

function DrawerTitle({ member, index }: { member: DraftMember; index: number }) {
  const { t } = useTranslation();
  return (
    <span>
      {t(
        member.targetKind === 'QUERY'
          ? 'requestGroups.builder.drawerTitleQuery'
          : 'requestGroups.builder.drawerTitleApi',
        { index: index + 1 },
      )}{' '}
      <span className="muted u-fw-400">
        · {targetKindLabel(t, member.targetKind)}
      </span>
    </span>
  );
}

function QueryMemberEditor({
  member,
  datasources,
  onChange,
  onClose,
}: {
  member: DraftMember;
  datasources: Datasource[];
  onChange: (next: DraftMember) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const pickerId = useId();
  const ds = datasources.find((d) => d.id === member.datasourceId) ?? null;
  const authoring = useQueryAuthoring({
    ds,
    sql: member.sqlText,
    onSqlChange: (next) => onChange({ ...member, sqlText: next }),
  });

  return (
    <div className="u-flex u-col u-gap-4">
      <div className="u-flex u-gap-2 u-items-end u-wrap">
        <div className="u-flex-1" style={{ minWidth: 260 }}>
          {/* Not wrapped around the picker: the name of the star in it would become part of the label. */}
          <label htmlFor={pickerId} className="muted u-block u-mb-1">
            {t('requestGroups.builder.datasource')}
          </label>
          <DatasourceSelect
            id={pickerId}
            className="u-w-full"
            placeholder={t('requestGroups.builder.selectDatasource')}
            value={member.datasourceId ?? undefined}
            onChange={(v) => onChange({ ...member, datasourceId: v })}
            datasources={datasources}
          />
        </div>
        <Space wrap>
          <Button icon={<BookOutlined />} disabled={!ds} onClick={authoring.openTemplates}>
            {t('editor.templates_button')}
          </Button>
          <Button
            icon={<SaveOutlined />}
            disabled={!ds || !member.sqlText.trim()}
            onClick={authoring.openSaveTemplate}
          >
            {t('editor.save_template_button')}
          </Button>
          <Button
            icon={authoring.dryRunning ? <LoadingOutlined /> : <ExperimentOutlined />}
            disabled={!ds || !authoring.canDryRun}
            onClick={authoring.dryRun}
          >
            {authoring.dryRunning ? t('editor.dry_running_button') : t('editor.dry_run_button')}
          </Button>
          {authoring.aiSupported && (
            <Button
              icon={authoring.analyzing ? <LoadingOutlined /> : <ThunderboltOutlined />}
              disabled={!authoring.canAnalyze}
              onClick={authoring.analyze}
            >
              {authoring.analyzing ? t('editor.analyzing_button') : t('editor.analyze_button')}
            </Button>
          )}
        </Space>
      </div>
      {ds ? (
        <QueryAuthoringPanel
          authoring={authoring}
          ds={ds}
          datasources={datasources}
          onChangeDs={(id) => onChange({ ...member, datasourceId: id })}
          sql={member.sqlText}
          variant="drawer"
          editorHeight={240}
          footer={
            <Checkbox
              checked={member.transactional}
              onChange={(e) => onChange({ ...member, transactional: e.target.checked })}
            >
              {t('requestGroups.builder.transactional')}
            </Checkbox>
          }
        />
      ) : (
        <div className="muted u-p-6 u-text-center">
          {t('requestGroups.builder.pickDatasourceFirst')}
        </div>
      )}
      <DrawerFooter onClose={onClose} />
    </div>
  );
}

function ApiMemberEditor({
  member,
  connectors,
  onChange,
  onClose,
}: {
  member: DraftMember;
  connectors: ApiConnector[];
  onChange: (next: DraftMember) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const connector = connectors.find((c) => c.id === member.connectorId) ?? null;
  const value = {
    operationId: member.operationId,
    verb: member.verb,
    requestPath: member.requestPath,
    composition: member.composition,
  };
  const handleChange = (next: typeof value) =>
    onChange({
      ...member,
      operationId: next.operationId,
      verb: next.verb,
      requestPath: next.requestPath,
      composition: next.composition,
    });
  const authoring = useApiAuthoring({ connector, value, onChange: handleChange });

  return (
    <div className="u-flex u-col u-gap-4">
      <ApiAuthoringPanel
        authoring={authoring}
        connector={connector}
        value={value}
        onChange={handleChange}
        layout="drawer"
        header={
          <div className="u-flex u-gap-2 u-items-end u-wrap">
            <label className="u-flex-1" style={{ minWidth: 260 }}>
              <div className="muted u-mb-1">
                {t('requestGroups.builder.connector')}
              </div>
              <Select
                className="u-w-full"
                showSearch={{ optionFilterProp: 'label' }}
                placeholder={t('requestGroups.builder.selectConnector')}
                value={member.connectorId ?? undefined}
                onChange={(v) => onChange({ ...member, connectorId: v, operationId: null })}
                options={connectors.map((c) => ({ value: c.id, label: c.name }))}
              />
            </label>
            <Button
              icon={authoring.analyzing ? <LoadingOutlined /> : <ThunderboltOutlined />}
              disabled={!authoring.canAnalyze}
              onClick={authoring.analyze}
            >
              {t('apiGov.editor.analyze')}
            </Button>
          </div>
        }
      />
      <DrawerFooter onClose={onClose} />
    </div>
  );
}

function DrawerFooter({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation();
  return (
    <div className="u-flex u-justify-end">
      <Button type="primary" onClick={onClose} data-testid="group-member-edit-done">
        {t('requestGroups.builder.done')}
      </Button>
    </div>
  );
}
