import type { ReactNode } from 'react';
import { Command } from 'cmdk';
import { useTranslation } from 'react-i18next';
import {
  ApiOutlined,
  DatabaseOutlined,
  EditOutlined,
  HistoryOutlined,
  KeyOutlined,
  PartitionOutlined,
  RobotOutlined,
  SettingOutlined,
  SnippetsOutlined,
  UserOutlined,
  UsergroupAddOutlined,
} from '@ant-design/icons';
import { StatusPill } from '@/components/common/StatusPill';
import { buildRequestAccessUrl } from '@/pages/access-requests/accessRequestPrefill';
import type { QueryListItem, QueryTemplate, User } from '@/types/api';
import { apiProtocolLabel, dbTypeLabel, pipelineProviderLabel } from '@/utils/enumLabels';
import { userDisplay } from '@/utils/userDisplay';
import { ENTITY_VALUE_PREFIX } from './paletteFilter';
import type { EntityGroups } from './useEntitySearch';

interface RowProps {
  /** Unique in the palette, e.g. `datasource:<id>`. */
  id: string;
  icon: ReactNode;
  label: string;
  hint?: string | null;
  mono?: boolean;
  /** An action on the entity in the row above. */
  action?: boolean;
  onSelect: () => void;
  children?: ReactNode;
}

function Row({ id, icon, label, hint, mono, action, onSelect, children }: RowProps) {
  return (
    <Command.Item
      value={`${ENTITY_VALUE_PREFIX}${id}`}
      className={action ? 'af-cmd-action' : undefined}
      onSelect={onSelect}
    >
      <span className="af-cmd-icon" aria-hidden>{icon}</span>
      <span className={mono ? 'af-cmd-label mono' : 'af-cmd-label'} title={label}>{label}</span>
      <span className="af-cmd-hint" title={hint ?? undefined}>{hint}</span>
      {children}
    </Command.Item>
  );
}

export function QueryRow({ query, onSelect }: { query: QueryListItem; onSelect: () => void }) {
  return (
    <Row
      id={`query:${query.id}`}
      icon={<HistoryOutlined />}
      label={query.id.slice(0, 8)}
      hint={query.datasource.name}
      mono
      onSelect={onSelect}
    >
      <StatusPill status={query.status} />
    </Row>
  );
}

interface EntityResultsProps {
  groups: EntityGroups;
  /** Whether the user's menu holds the page an action leads to. */
  inNav: (navId: string) => boolean;
  onGo: (to: string, state?: Record<string, unknown>) => void;
  onUseTemplate: (template: QueryTemplate) => void;
}

/** What the server found for the typed text, each entity followed by its actions (#1479). */
export function EntityResults({ groups, inNav, onGo, onUseTemplate }: EntityResultsProps) {
  const { t } = useTranslation();

  const userTarget = (user: User) =>
    user.principal_type === 'SERVICE_ACCOUNT' && inNav('service-accounts')
      ? `/admin/service-accounts/${user.id}`
      : `/admin/users?q=${encodeURIComponent(user.email)}`;

  return (
    <>
      {groups.queries.length > 0 && (
        <Command.Group heading={t('command.group_queries_search')}>
          {groups.queries.map((q) => (
            <QueryRow key={q.id} query={q} onSelect={() => onGo(`/queries/${q.id}`)} />
          ))}
        </Command.Group>
      )}
      {groups.datasources.length > 0 && (
        <Command.Group heading={t('command.group_datasources')}>
          {groups.datasources.flatMap((d) => {
            const openSettings = inNav('datasources')
              ? () => onGo(`/datasources/${d.id}/settings`)
              : null;
            // The editor cannot select an inactive datasource.
            const newQuery = inNav('editor') && d.active
              ? () => onGo('/editor', { datasourceId: d.id })
              : null;
            const open = openSettings ?? newQuery;
            if (!open) return [];
            return [
              <Row
                key={d.id}
                id={`datasource:${d.id}`}
                icon={<DatabaseOutlined />}
                label={d.name}
                hint={dbTypeLabel(t, d.db_type)}
                onSelect={open}
              />,
              openSettings && (
                <Row
                  key={`${d.id}-settings`}
                  id={`datasource:${d.id}:settings`}
                  icon={<SettingOutlined />}
                  label={t('command.action_open_settings')}
                  hint={d.name}
                  action
                  onSelect={openSettings}
                />
              ),
              newQuery && (
                <Row
                  key={`${d.id}-query`}
                  id={`datasource:${d.id}:query`}
                  icon={<EditOutlined />}
                  label={t('command.action_new_query_on', { name: d.name })}
                  action
                  onSelect={newQuery}
                />
              ),
            ];
          })}
        </Command.Group>
      )}
      {groups.templates.length > 0 && (
        <Command.Group heading={t('command.group_templates')}>
          {groups.templates.flatMap((template) => [
            <Row
              key={template.id}
              id={`template:${template.id}`}
              icon={<SnippetsOutlined />}
              label={template.name}
              hint={template.description}
              onSelect={() => onUseTemplate(template)}
            />,
            <Row
              key={`${template.id}-use`}
              id={`template:${template.id}:use`}
              icon={<EditOutlined />}
              label={t('command.action_use_template')}
              hint={template.name}
              action
              onSelect={() => onUseTemplate(template)}
            />,
          ])}
        </Command.Group>
      )}
      {groups.connectors.length > 0 && (
        <Command.Group heading={t('command.group_connectors')}>
          {groups.connectors.flatMap((c) => {
            const openSettings = inNav('api-connectors')
              ? () => onGo(`/api-connectors/${c.id}/settings`)
              : null;
            return [
              <Row
                key={c.id}
                id={`connector:${c.id}`}
                icon={<ApiOutlined />}
                label={c.name}
                hint={apiProtocolLabel(t, c.protocol)}
                onSelect={openSettings ?? (() => onGo('/api-editor', { connectorId: c.id }))}
              />,
              openSettings && (
                <Row
                  key={`${c.id}-settings`}
                  id={`connector:${c.id}:settings`}
                  icon={<SettingOutlined />}
                  label={t('command.action_open_settings')}
                  hint={c.name}
                  action
                  onSelect={openSettings}
                />
              ),
            ];
          })}
        </Command.Group>
      )}
      {groups.pipelines.length > 0 && (
        <Command.Group heading={t('command.group_pipelines')}>
          {groups.pipelines.map((p) => (
            <Row
              key={p.id}
              id={`pipeline:${p.id}`}
              icon={<PartitionOutlined />}
              label={p.name}
              hint={pipelineProviderLabel(t, p.provider)}
              onSelect={() => onGo(`/admin/deployment-pipelines/${p.id}`)}
            />
          ))}
        </Command.Group>
      )}
      {groups.users.length > 0 && (
        <Command.Group heading={t('command.group_users')}>
          {groups.users.map((u) => {
            const label = userDisplay(u.display_name, u.email);
            return (
              <Row
                key={u.id}
                id={`user:${u.id}`}
                icon={u.principal_type === 'SERVICE_ACCOUNT' ? <RobotOutlined /> : <UserOutlined />}
                label={label}
                hint={label === u.email ? null : u.email}
                onSelect={() => onGo(userTarget(u))}
              />
            );
          })}
        </Command.Group>
      )}
      {groups.groups.length > 0 && (
        <Command.Group heading={t('command.group_groups')}>
          {groups.groups.map((g) => (
            <Row
              key={g.id}
              id={`group:${g.id}`}
              icon={<UsergroupAddOutlined />}
              label={g.name}
              hint={g.description}
              onSelect={() => onGo(`/admin/groups/${g.id}`)}
            />
          ))}
        </Command.Group>
      )}
      {groups.requestable.length > 0 && (
        <Command.Group heading={t('command.group_request_access')}>
          {groups.requestable.map((d) => (
            <Row
              key={d.id}
              id={`request:${d.id}`}
              icon={<KeyOutlined />}
              label={t('command.action_request_access_to', { name: d.name })}
              onSelect={() => onGo(buildRequestAccessUrl({ datasource_id: d.id }))}
            />
          ))}
        </Command.Group>
      )}
    </>
  );
}
