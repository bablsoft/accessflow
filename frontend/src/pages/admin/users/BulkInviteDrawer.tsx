import { useEffect, useMemo, useRef, useState } from 'react';
import { Button, Drawer, Form, Input, Select, Tabs, Upload } from 'antd';
import { DownloadOutlined, InboxOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { WizardStep, WizardSteps, useDirtyClose } from '@/components/layout';
import { LoadError } from '@/components/common/LoadError';
import { bulkInvite, invitationKeys } from '@/api/admin';
import { groupKeys, listAllGroups } from '@/api/groups';
import { listRoles, roleKeys } from '@/api/roles';
import { downloadBlob } from '@/utils/downloadBlob';
import { usePermission } from '@/utils/permissions';
import { defaultRoleId, roleSelectOptions } from '@/utils/roleOptions';
import { BulkInvitePreview } from './BulkInvitePreview';
import { BulkInviteResult, type SentInviteRow } from './BulkInviteResult';
import { InviteGroupsField } from './InviteGroupsField';
import {
  MAX_INVITE_ROWS,
  inviteCsvTemplate,
  parseInviteCsv,
  parsePastedEmails,
  resolveInviteRows,
  toBulkInviteInput,
  type InviteBatch,
  type InviteCsv,
  type RawInviteRow,
  type ReadyInviteRow,
} from './bulkInviteParse';

const MAX_FILE_BYTES = 1024 * 1024;

type StepKey = 'input' | 'preview' | 'result';
type Source = 'paste' | 'csv';

interface BulkInviteFormValues {
  emails?: string;
  role_id: string;
  group_ids?: string[];
}

interface Draft {
  /** What the rows were read from: the pasted text, or the parsed file. */
  origin: string | InviteCsv;
  rows: RawInviteRow[];
  unknownColumns: string[];
  batch: InviteBatch;
}

interface BulkInviteDrawerProps {
  open: boolean;
  onClose: () => void;
}

/** Invites several people from a pasted list or a CSV file (#1494). */
export function BulkInviteDrawer({ open, onClose }: BulkInviteDrawerProps) {
  // Every opening starts over, also when it comes while the drawer is still sliding out.
  const [session, setSession] = useState({ open, id: 0 });
  if (open !== session.open) {
    setSession({ open, id: open ? session.id + 1 : session.id });
  }
  return <BulkInviteSession key={session.id} open={open} onClose={onClose} />;
}

function BulkInviteSession({ open, onClose }: BulkInviteDrawerProps) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  // The server refuses groups from anyone else, and the group list is behind the same permission.
  const canManageGroups = usePermission('GROUP_MANAGE');
  const [form] = Form.useForm<BulkInviteFormValues>();
  const { markDirty, close } = useDirtyClose(open);
  const bodyRef = useRef<HTMLDivElement>(null);
  const [step, setStep] = useState<StepKey>('input');
  const [source, setSource] = useState<Source>('paste');
  const [file, setFile] = useState<{ name: string; csv: InviteCsv } | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);
  const [fileNeedsGroups, setFileNeedsGroups] = useState(false);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [results, setResults] = useState<SentInviteRow[]>([]);

  const rolesQuery = useQuery({ queryKey: roleKeys.lists(), queryFn: listRoles, enabled: open });
  const roles = useMemo(() => rolesQuery.data ?? [], [rolesQuery.data]);
  const groupsQuery = useQuery({
    queryKey: groupKeys.lists(),
    queryFn: () => listAllGroups(),
    enabled: open && canManageGroups,
  });
  const groups = useMemo(() => groupsQuery.data ?? [], [groupsQuery.data]);

  // The roles may load after the admin started typing, so nothing but an empty role is touched.
  const defaultRole = defaultRoleId(roles);
  useEffect(() => {
    if (open && defaultRole && !form.getFieldValue('role_id')) {
      form.setFieldsValue({ role_id: defaultRole });
    }
  }, [open, form, defaultRole]);

  const rows = useMemo(
    () =>
      draft ? resolveInviteRows(draft.rows, draft.batch, roles, groups, canManageGroups) : [],
    [draft, roles, groups, canManageGroups],
  );
  const ready = rows.filter((row): row is ReadyInviteRow => row.state === 'ready');

  const goTo = (next: StepKey) => {
    setStep(next);
    // After the step is on screen, so that a screen reader starts at its heading.
    requestAnimationFrame(() =>
      bodyRef.current?.querySelector<HTMLElement>('[data-wizard-heading]')?.focus(),
    );
  };

  const sendMutation = useMutation({
    mutationFn: ({ sent, batch }: { sent: ReadyInviteRow[]; batch: InviteBatch }) =>
      bulkInvite(toBulkInviteInput(sent, batch)),
    onSuccess: (answers, { sent }) => {
      setResults(
        answers.map((answer, i) => ({
          ...answer,
          key: i,
          email: sent[i]?.email ?? answer.email ?? '',
        })),
      );
      goTo('result');
    },
    // Also after a failure: the server may have sent a part of the batch.
    onSettled: () => void queryClient.invalidateQueries({ queryKey: invitationKeys.all }),
  });
  const sending = sendMutation.isPending;

  const readFile = async (picked: File) => {
    setFile(null);
    setFileError(null);
    setFileNeedsGroups(false);
    if (!picked.name.toLowerCase().endsWith('.csv')) {
      setFileError(t('admin.users.bulk_invite.file_wrong_type'));
      return;
    }
    if (picked.size > MAX_FILE_BYTES) {
      setFileError(t('admin.users.bulk_invite.file_too_large'));
      return;
    }
    try {
      const csv = parseInviteCsv(await picked.text());
      setFile({ name: picked.name, csv });
      if (!csv.ok) {
        setFileError(
          t(`admin.users.bulk_invite.csv_errors.${csv.error}` as const, { column: csv.column }),
        );
      }
      markDirty();
    } catch {
      // The file was moved, or the browser may not read it.
      setFileError(t('admin.users.bulk_invite.file_unreadable'));
    }
  };

  const showPreview = (values: BulkInviteFormValues) => {
    const batch = { roleId: values.role_id, groupIds: values.group_ids ?? [] };
    const preview = (
      origin: Draft['origin'],
      read: RawInviteRow[],
      unknownColumns: string[] = [],
    ) => {
      // Rows removed earlier stay removed while the list is the same, for example after going
      // back to change the role. An emptied list starts over.
      const kept = draft?.origin === origin && draft.rows.length > 0;
      setDraft({ origin, rows: kept ? draft.rows : read, unknownColumns, batch });
      goTo('preview');
    };
    sendMutation.reset();
    if (source === 'paste') {
      const text = values.emails ?? '';
      preview(text, parsePastedEmails(text));
      return;
    }
    if (!file) {
      setFileError((current) => current ?? t('admin.users.bulk_invite.file_required'));
      return;
    }
    if (!file.csv.ok) return;
    const { rows: csvRows, unknownColumns } = file.csv;
    // Otherwise every group would be reported as unknown.
    if (canManageGroups && !groupsQuery.data && csvRows.some((row) => row.groups.length > 0)) {
      setFileNeedsGroups(true);
      return;
    }
    preview(file.csv, csvRows, unknownColumns);
  };

  const removeRow = (key: number) =>
    setDraft((current) =>
      current && { ...current, rows: current.rows.filter((row) => row.key !== key) },
    );

  const requestClose = () => {
    // Not while sending: the answer belongs to this drawer.
    if (sending) return;
    if (step === 'result') onClose();
    else close(onClose);
  };

  const shownFileError =
    fileError ??
    (fileNeedsGroups && !groupsQuery.data
      ? t('admin.users.bulk_invite.file_groups_unavailable')
      : null);
  const namesLoading = rolesQuery.isPending || (canManageGroups && groupsQuery.isPending);

  return (
    <Drawer
      open={open}
      onClose={requestClose}
      size="min(960px, 100vw)"
      destroyOnHidden
      title={t('admin.users.bulk_invite.title')}
      footer={
        <div className="u-flex u-justify-end u-gap-2">
          {step === 'input' && (
            <>
              <Button onClick={requestClose}>{t('common.cancel')}</Button>
              <Button
                type="primary"
                disabled={namesLoading || !rolesQuery.data}
                onClick={() => form.submit()}
              >
                {t('admin.users.bulk_invite.continue')}
              </Button>
            </>
          )}
          {step === 'preview' && draft && (
            <>
              <Button disabled={sending} onClick={() => goTo('input')}>
                {t('common.back')}
              </Button>
              <Button
                type="primary"
                loading={sending}
                disabled={ready.length === 0 || ready.length > MAX_INVITE_ROWS}
                onClick={() => sendMutation.mutate({ sent: ready, batch: draft.batch })}
              >
                {t('admin.users.bulk_invite.send')}
              </Button>
            </>
          )}
          {step === 'result' && (
            <>
              <Button
                onClick={() => {
                  onClose();
                  navigate('/admin/users?tab=invitations');
                }}
              >
                {t('admin.users.bulk_invite.view_invitations')}
              </Button>
              <Button type="primary" onClick={onClose}>
                {t('common.close')}
              </Button>
            </>
          )}
        </div>
      }
    >
      <div ref={bodyRef} className="u-flex u-col u-gap-5">
        <WizardSteps<StepKey>
          ariaLabel={t('admin.users.bulk_invite.steps_label')}
          current={step}
          steps={[
            { key: 'input', title: t('admin.users.bulk_invite.step_input') },
            { key: 'preview', title: t('admin.users.bulk_invite.step_preview') },
            { key: 'result', title: t('admin.users.bulk_invite.step_result') },
          ]}
          canOpen={(key) => key === 'input' && step === 'preview' && !sending}
          onOpen={goTo}
        />
        {/* Around every step, so that going back finds the values again. */}
        <Form<BulkInviteFormValues>
          form={form}
          name="bulk-invite"
          clearOnDestroy
          layout="vertical"
          onValuesChange={markDirty}
          onFinish={showPreview}
        >
          {step === 'input' && (
            <WizardStep
              title={t('admin.users.bulk_invite.input_title')}
              description={t('admin.users.bulk_invite.input_description')}
            >
              <Tabs
                activeKey={source}
                onChange={(key) => setSource(key as Source)}
                // The hidden tab's field must not be validated.
                destroyOnHidden
                items={[
                  {
                    key: 'paste',
                    label: t('admin.users.bulk_invite.tab_paste'),
                    children: (
                      <Form.Item
                        name="emails"
                        label={t('admin.users.bulk_invite.label_emails')}
                        extra={t('admin.users.bulk_invite.emails_help')}
                        rules={[
                          {
                            validator: (_rule, value?: string) =>
                              parsePastedEmails(value ?? '').length > 0
                                ? Promise.resolve()
                                : Promise.reject(
                                    new Error(t('admin.users.bulk_invite.emails_required')),
                                  ),
                          },
                        ]}
                        required
                        validateTrigger="onSubmit"
                      >
                        <Input.TextArea rows={8} autoComplete="off" spellCheck={false} />
                      </Form.Item>
                    ),
                  },
                  {
                    key: 'csv',
                    label: t('admin.users.bulk_invite.tab_csv'),
                    children: (
                      <Form.Item
                        label={t('admin.users.bulk_invite.label_file')}
                        required
                        validateStatus={shownFileError ? 'error' : undefined}
                        help={shownFileError && <span role="alert">{shownFileError}</span>}
                        extra={
                          <>
                            <div>{t('admin.users.bulk_invite.file_help')}</div>
                            {roles.length > 0 && (
                              <div>
                                {t('admin.users.bulk_invite.file_roles', {
                                  roles: roles.map((role) => role.name).join(', '),
                                })}
                              </div>
                            )}
                            <Button
                              type="link"
                              size="small"
                              className="u-px-0"
                              icon={<DownloadOutlined />}
                              onClick={() =>
                                downloadBlob({
                                  blob: new Blob([inviteCsvTemplate()], {
                                    type: 'text/csv;charset=utf-8',
                                  }),
                                  filename: 'accessflow-invitations.csv',
                                })
                              }
                            >
                              {t('admin.users.bulk_invite.download_template')}
                            </Button>
                          </>
                        }
                      >
                        <Upload.Dragger
                          multiple={false}
                          accept=".csv"
                          showUploadList={false}
                          // Read here and never uploaded.
                          beforeUpload={(picked) => {
                            void readFile(picked);
                            return false;
                          }}
                        >
                          <p className="ant-upload-drag-icon">
                            <InboxOutlined />
                          </p>
                          <p className="ant-upload-text">
                            {file?.name ?? t('admin.users.bulk_invite.file_select')}
                          </p>
                        </Upload.Dragger>
                      </Form.Item>
                    ),
                  },
                ]}
              />
              {rolesQuery.isError && (
                <div className="u-mb-4">
                  <LoadError
                    title={t('admin.users.bulk_invite.roles_load_error')}
                    error={rolesQuery.error}
                    onRetry={() => void rolesQuery.refetch()}
                    retrying={rolesQuery.isFetching}
                  />
                </div>
              )}
              <Form.Item
                name="role_id"
                label={t('admin.users.label_role')}
                rules={[{ required: true, message: t('validation.invite.role_required') }]}
              >
                <Select
                  options={roleSelectOptions(roles, t, 'id')}
                  loading={rolesQuery.isLoading}
                />
              </Form.Item>
              {canManageGroups && <InviteGroupsField groupsQuery={groupsQuery} />}
            </WizardStep>
          )}
        </Form>
        {step === 'preview' && draft && (
          <BulkInvitePreview
            rows={rows}
            unknownColumns={draft.unknownColumns}
            error={sendMutation.error}
            sending={sending}
            onRemove={removeRow}
          />
        )}
        {step === 'result' && <BulkInviteResult rows={results} />}
      </div>
    </Drawer>
  );
}
