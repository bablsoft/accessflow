import { useEffect, useMemo, useRef, useState } from 'react';
import {
  App,
  Button,
  Card,
  Checkbox,
  DatePicker,
  Dropdown,
  Form,
  Input,
  Skeleton,
  Space,
} from 'antd';
import { DatabaseOutlined, ApiOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useNavigate, useParams } from 'react-router-dom';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Page } from '@/components/layout';
import {
  DndContext,
  KeyboardSensor,
  PointerSensor,
  closestCenter,
  useSensor,
  useSensors,
  type DragEndEvent,
} from '@dnd-kit/core';
import {
  SortableContext,
  arrayMove,
  sortableKeyboardCoordinates,
  verticalListSortingStrategy,
} from '@dnd-kit/sortable';
import { PageHeader } from '@/components/common/PageHeader';
import { DetailLoadErrorPage, DetailRefreshError } from '@/components/common/DetailLoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { RiskPill } from '@/components/common/RiskPill';
import { EmptyState } from '@/components/common/EmptyState';
import { datasourceKeys, listDatasources } from '@/api/datasources';
import { apiConnectorKeys, listApiConnectors } from '@/api/apiConnectors';
import {
  createRequestGroup,
  getRequestGroup,
  requestGroupKeys,
  submitRequestGroup,
  updateRequestGroup,
} from '@/api/requestGroups';
import type { SaveRequestGroupInput } from '@/types/api';
import { useAuthStore } from '@/store/authStore';
import { aggregateRisk } from '@/utils/requestGroupRisk';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { useMountedRef } from '@/hooks/useMountedRef';
import { ApiErrorNotice } from '@/components/common/ApiErrorNotice';
import { GroupMemberCard } from './GroupMemberCard';
import { GroupMemberEditDrawer } from './GroupMemberEditDrawer';
import {
  memberFromItem,
  memberToBody,
  memberValid,
  newMember,
  type DraftMember,
} from './groupBuilder';

export default function GroupBuilderPage() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const navigate = useNavigate();
  // `/request-groups/:id/edit` re-opens an owned DRAFT in the builder (#559).
  const { id: editId } = useParams<{ id: string }>();
  const userId = useAuthStore((s) => s.user?.id);

  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [continueOnError, setContinueOnError] = useState(false);
  const [members, setMembers] = useState<DraftMember[]>([]);
  const [groupId, setGroupId] = useState<string | null>(null);
  const [breakGlass, setBreakGlass] = useState(false);
  const [scheduledFor, setScheduledFor] = useState<Dayjs | null>(null);
  const [editingKey, setEditingKey] = useState<string | null>(null);

  const datasourcesQuery = useQuery({
    queryKey: datasourceKeys.list({ size: 100 }),
    queryFn: () => listDatasources({ size: 100 }),
  });
  const connectorsQuery = useQuery({
    queryKey: apiConnectorKeys.list({ size: 100 }),
    queryFn: () => listApiConnectors({ size: 100 }),
  });

  const datasources = useMemo(
    () => (datasourcesQuery.data?.content ?? []).filter((d) => d.active),
    [datasourcesQuery.data],
  );
  const connectors = useMemo(() => connectorsQuery.data?.content ?? [], [connectorsQuery.data]);

  const editGroupQuery = useQuery({
    queryKey: editId ? requestGroupKeys.detail(editId) : ['request-groups', 'detail', 'none'],
    queryFn: () => getRequestGroup(editId as string),
    enabled: !!editId,
  });

  const loadFailure = useLoadFailure(editGroupQuery);

  // Hydrate the form exactly once per opened draft; live edits must not be clobbered by refetches.
  const hydratedGroupId = useRef<string | null>(null);
  useEffect(() => {
    const group = editGroupQuery.data;
    if (!editId || !group || hydratedGroupId.current === group.id) {
      return;
    }
    if (group.status !== 'DRAFT' || group.submitted_by_user_id !== userId) {
      message.warning(t('requestGroups.builder.notEditable'));
      navigate(`/request-groups/${group.id}`, { replace: true });
      return;
    }
    hydratedGroupId.current = group.id;
    setName(group.name);
    setDescription(group.description ?? '');
    setContinueOnError(group.continue_on_error);
    setMembers(group.items.map(memberFromItem));
    setGroupId(group.id);
  }, [editId, editGroupQuery.data, userId, message, navigate, t]);

  const sensors = useSensors(
    useSensor(PointerSensor),
    useSensor(KeyboardSensor, { coordinateGetter: sortableKeyboardCoordinates }),
  );

  const aggregate = useMemo(
    () =>
      aggregateRisk(
        members.map((m) => ({ ai_risk_level: m.aiRiskLevel, ai_risk_score: m.aiRiskScore })),
      ),
    [members],
  );

  const nameValid = name.trim().length >= 1 && name.length <= 255;
  const descriptionValid = description.length <= 4000;
  const allMembersValid = members.length >= 1 && members.every(memberValid);
  const scheduleInPast = !!scheduledFor && !scheduledFor.isAfter(dayjs());
  const canSave = nameValid && descriptionValid && allMembersValid;

  const draft = useMemo<SaveRequestGroupInput>(
    () => ({
      name: name.trim(),
      description: description.trim() || null,
      continue_on_error: continueOnError,
      items: members.map(memberToBody),
    }),
    [name, description, continueOnError, members],
  );
  // What Submit sends now: another object after every edit of it.
  const submission = useMemo(
    () => ({
      draft,
      options: {
        break_glass: breakGlass,
        scheduled_for: scheduledFor ? scheduledFor.toISOString() : null,
      },
    }),
    [draft, breakGlass, scheduledFor],
  );
  const mounted = useMountedRef();
  const [submitFailure, setSubmitFailure] = useState<{
    error: unknown;
    submission: typeof submission;
    at: number;
  } | null>(null);

  const saveMutation = useMutation({
    mutationFn: async () =>
      groupId ? updateRequestGroup(groupId, draft) : createRequestGroup(draft),
    onSuccess: (saved) => {
      setGroupId(saved.id);
      message.success(t('requestGroups.builder.saved'));
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('requestGroups.error'))),
  });

  const submitMutation = useMutation({
    mutationFn: async (sent: typeof submission) => {
      const saved = groupId
        ? await updateRequestGroup(groupId, sent.draft)
        : await createRequestGroup(sent.draft);
      // Before the submission: when that fails, the next try must not create a second draft.
      setGroupId(saved.id);
      await submitRequestGroup(saved.id, sent.options);
      return saved;
    },
    onSuccess: (saved) => {
      message.success(t('requestGroups.builder.submitted'));
      navigate(`/request-groups/${saved.id}`);
    },
    onMutate: () => setSubmitFailure(null),
    onError: (error, sent) => {
      setSubmitFailure({ error, submission: sent, at: Date.now() });
      // Nothing else would say that it failed when the notice is not there.
      if (!mounted.current || sent !== submission) {
        showApiError(message, error, (e) => apiErrorMessage(e, () => t('requestGroups.error')));
      }
    },
  });
  // Shown only for what was submitted, so an edit clears it.
  const currentFailure = submitFailure?.submission === submission ? submitFailure : null;
  const canSubmit = canSave && !scheduleInPast;

  const addMember = (kind: DraftMember['targetKind']) => {
    const member = newMember(kind);
    setMembers((prev) => [...prev, member]);
    // Drop the author straight into the full editing surface for the new step.
    setEditingKey(member.key);
  };

  const updateMember = (key: string, next: DraftMember) =>
    setMembers((prev) => prev.map((m) => (m.key === key ? next : m)));

  const removeMember = (key: string) =>
    setMembers((prev) => prev.filter((m) => m.key !== key));

  const onDragEnd = (event: DragEndEvent) => {
    const { active, over } = event;
    if (!over || active.id === over.id) return;
    setMembers((prev) => {
      const from = prev.findIndex((m) => m.key === active.id);
      const to = prev.findIndex((m) => m.key === over.id);
      if (from < 0 || to < 0) return prev;
      return arrayMove(prev, from, to);
    });
  };

  if (editId && !editGroupQuery.data && loadFailure) {
    return (
      <DetailLoadErrorPage
        title={t('requestGroups.list.title')}
        failure={loadFailure}
        backTo="/request-groups"
      />
    );
  }

  if (editId && (editGroupQuery.isLoading || !groupId)) {
    return (
      <div className="u-p-6" data-testid="group-builder-loading">
        <Skeleton active paragraph={{ rows: 6 }} />
      </div>
    );
  }

  const editingMember = members.find((m) => m.key === editingKey) ?? null;

  return (
    <Page>
      <PageHeader
        title={editId ? t('requestGroups.builder.editTitle') : t('requestGroups.builder.title')}
        subtitle={t('requestGroups.builder.subtitle')}
        actions={
          <Button onClick={() => navigate('/request-groups')}>{t('common.back')}</Button>
        }
      />
      {loadFailure && (
        <div className="u-px-gutter u-pt-4">
          <DetailRefreshError failure={loadFailure} />
        </div>
      )}
      <div
        className="af-main-aside u-flex-1 u-p-6 u-gap-5 u-overflow-auto"
      >
        <div className="u-flex u-col u-gap-4">
          <Card size="small">
            <Form layout="vertical">
              <Form.Item
                label={t('requestGroups.builder.name')}
                required
                validateStatus={name && !nameValid ? 'error' : undefined}
                help={name && !nameValid ? t('requestGroups.builder.nameRule') : undefined}
              >
                <Input
                  id="group-name-input"
                  value={name}
                  maxLength={255}
                  onChange={(e) => setName(e.target.value)}
                  placeholder={t('requestGroups.builder.namePlaceholder')}
                />
              </Form.Item>
              <Form.Item
                label={t('requestGroups.builder.description')}
                validateStatus={!descriptionValid ? 'error' : undefined}
                help={!descriptionValid ? t('requestGroups.builder.descriptionRule') : undefined}
              >
                <Input.TextArea
                  rows={2}
                  value={description}
                  maxLength={4000}
                  onChange={(e) => setDescription(e.target.value)}
                />
              </Form.Item>
              <Checkbox
                checked={continueOnError}
                onChange={(e) => setContinueOnError(e.target.checked)}
              >
                {t('requestGroups.builder.continueOnError')}
              </Checkbox>
              <div className="muted u-text-xs u-mt-1">
                {t('requestGroups.builder.continueOnErrorHint')}
              </div>
            </Form>
          </Card>

          {members.length === 0 ? (
            <Card size="small">
              <EmptyState
                title={t('requestGroups.builder.emptyTitle')}
                description={t('requestGroups.builder.emptyDescription')}
              />
            </Card>
          ) : (
            <DndContext sensors={sensors} collisionDetection={closestCenter} onDragEnd={onDragEnd}>
              <SortableContext
                items={members.map((m) => m.key)}
                strategy={verticalListSortingStrategy}
              >
                <div className="u-flex u-col u-gap-3">
                  {members.map((m, i) => (
                    <GroupMemberCard
                      key={m.key}
                      member={m}
                      index={i}
                      datasources={datasources}
                      connectors={connectors}
                      onEdit={() => setEditingKey(m.key)}
                      onRemove={() => removeMember(m.key)}
                    />
                  ))}
                </div>
              </SortableContext>
            </DndContext>
          )}

          <Dropdown
            menu={{
              items: [
                {
                  key: 'QUERY',
                  icon: <DatabaseOutlined />,
                  label: t('requestGroups.builder.addQuery'),
                  onClick: () => addMember('QUERY'),
                },
                {
                  key: 'API_CALL',
                  icon: <ApiOutlined />,
                  label: t('requestGroups.builder.addApiCall'),
                  onClick: () => addMember('API_CALL'),
                },
              ],
            }}
          >
            <Button icon={<PlusOutlined />}>{t('requestGroups.builder.addStep')}</Button>
          </Dropdown>
        </div>

        <div className="u-flex u-col u-gap-4">
          <Card size="small" title={t('requestGroups.builder.aggregateRisk')}>
            {aggregate ? (
              <RiskPill level={aggregate.level} score={aggregate.score} />
            ) : (
              <span className="muted">{t('requestGroups.builder.noRiskYet')}</span>
            )}
            <div className="muted u-text-xs u-mt-2">
              {t('requestGroups.builder.aggregateRiskHint')}
            </div>
          </Card>

          <Card size="small" title={t('requestGroups.builder.submitOptions')}>
            <Space orientation="vertical" className="u-w-full" size={10}>
              <label className="u-block">
                <div className="muted u-mb-1">
                  {t('requestGroups.builder.scheduleFor')}
                </div>
                <DatePicker
                  showTime
                  className="u-w-full"
                  format="YYYY-MM-DD HH:mm"
                  value={scheduledFor}
                  onChange={setScheduledFor}
                />
                {scheduleInPast && (
                  <div className="u-fg-danger u-text-xs u-mt-1">
                    {t('requestGroups.builder.scheduleInPast')}
                  </div>
                )}
              </label>
              <Checkbox checked={breakGlass} onChange={(e) => setBreakGlass(e.target.checked)}>
                {t('requestGroups.builder.breakGlass')}
              </Checkbox>
            </Space>
          </Card>

          {currentFailure && (
            <ApiErrorNotice
              error={currentFailure.error}
              failedAt={currentFailure.at}
              fallback={t('requestGroups.error')}
              onRetry={canSubmit ? () => submitMutation.mutate(submission) : undefined}
              onDismiss={() => setSubmitFailure(null)}
              testId="submit-error-notice"
            />
          )}

          <Space>
            <Button
              onClick={() => saveMutation.mutate()}
              loading={saveMutation.isPending}
              disabled={!canSave}
            >
              {t('requestGroups.builder.saveDraft')}
            </Button>
            <Button
              type="primary"
              onClick={() => submitMutation.mutate(submission)}
              loading={submitMutation.isPending}
              disabled={!canSubmit}
            >
              {t('requestGroups.builder.submit')}
            </Button>
          </Space>
        </div>
      </div>
      <GroupMemberEditDrawer
        member={editingMember}
        index={members.findIndex((m) => m.key === editingKey)}
        datasources={datasources}
        connectors={connectors}
        onChange={(next) => updateMember(next.key, next)}
        onClose={() => setEditingKey(null)}
      />
    </Page>
  );
}
