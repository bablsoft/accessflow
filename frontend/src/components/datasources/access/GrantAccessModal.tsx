import { useEffect, useMemo } from 'react';
import { App, DatePicker, Form, InputNumber, Modal, Segmented, Select, Switch } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { BytesInput } from '@/components/common/BytesInput';
import { renderUserOption } from '@/components/common/renderUserOption';
import { listUsers, userKeys } from '@/api/admin';
import {
  datasourceKeys,
  getDatasourceSchema,
  grantGroupPermission,
  grantPermission,
} from '@/api/datasources';
import { groupKeys, listAllGroups } from '@/api/groups';
import { datasourceGrantErrorMessage } from '@/utils/apiErrors';
import { BYTES_CAP_MIN, supportsBytesCap } from '@/utils/bytesCap';
import { fmtNum } from '@/utils/dateFormat';
import {
  DENIED_COLUMNS_MAX,
  isQualifiedColumnRef,
  supportsDeniedColumns,
} from '@/utils/deniedColumns';
import {
  DENIED_SHAPES_MAX,
  deniedShapesPayload,
  supportsDeniedShapes,
} from '@/utils/deniedShapes';
import {
  DENIED_SCHEMAS_MAX,
  DENIED_TABLES_MAX,
  hasBlankEntry,
  isValidDeniedSchema,
  isValidDeniedTable,
} from '@/utils/deniedTables';
import { QUERY_SHAPES, enumOptions, queryShapeLabel } from '@/utils/enumLabels';
import { flattenSchemaToColumns } from '@/utils/schemaColumns';
import { showApiError } from '@/utils/showApiError';
import { userSelectOptions } from '@/utils/userOptions';
import type {
  CreateGroupPermissionInput,
  CreatePermissionInput,
  DatasourceGroupPermission,
  DatasourcePermission,
  DbType,
  QueryShape,
  User,
} from '@/types/api';

type GrantTarget = 'user' | 'group';

interface GrantFormValues {
  target: GrantTarget;
  user_id?: string;
  group_id?: string;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  can_break_glass: boolean;
  row_limit_override?: number | null;
  bytes_scanned_limit_override?: number | null;
  allowed_schemas?: string[];
  allowed_tables?: string[];
  restricted_columns?: string[];
  denied_columns?: string[];
  denied_schemas?: string[];
  denied_tables?: string[];
  denied_shapes?: QueryShape[];
  expires_at?: Dayjs | null;
}

interface GrantAccessModalProps {
  open: boolean;
  dsId: string;
  dbType: DbType;
  maxRowsPerQuery: number;
  existingUserIds: string[];
  existingGroupIds: string[];
  onClose: () => void;
}

export function GrantAccessModal({
  open,
  dsId,
  dbType,
  maxRowsPerQuery,
  existingUserIds,
  existingGroupIds,
  onClose,
}: GrantAccessModalProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<GrantFormValues>();
  const selectedSchemas = Form.useWatch('allowed_schemas', form);
  const target: GrantTarget = Form.useWatch('target', form) ?? 'user';
  const rowLimit = Form.useWatch('row_limit_override', form);
  // Non-blocking: the value is valid, it just cannot take effect (#946).
  const rowLimitHasNoEffect = typeof rowLimit === 'number' && rowLimit >= maxRowsPerQuery;

  const usersQuery = useQuery({
    queryKey: userKeys.list({ size: 100 }),
    queryFn: () => listUsers({ size: 100 }),
    enabled: open,
  });

  const groupsQuery = useQuery({
    queryKey: groupKeys.lists(),
    queryFn: () => listAllGroups(),
    enabled: open,
  });

  const schemaQuery = useQuery({
    queryKey: datasourceKeys.schema(dsId),
    queryFn: () => getDatasourceSchema(dsId),
    enabled: open,
    staleTime: 5 * 60_000,
    retry: false,
  });

  useEffect(() => {
    if (open) {
      form.resetFields();
    }
  }, [open, form]);

  const taken = useMemo(() => new Set(existingUserIds), [existingUserIds]);
  const eligible: User[] = useMemo(
    () =>
      (usersQuery.data?.content ?? []).filter((u) => u.active && !taken.has(u.id)),
    [usersQuery.data, taken],
  );

  const takenGroups = useMemo(() => new Set(existingGroupIds), [existingGroupIds]);
  const eligibleGroups = useMemo(
    () => (groupsQuery.data ?? []).filter((g) => !takenGroups.has(g.id)),
    [groupsQuery.data, takenGroups],
  );

  const schemaOptions = useMemo(
    () =>
      (schemaQuery.data?.schemas ?? []).map((s) => ({
        value: s.name,
        label: s.name,
      })),
    [schemaQuery.data],
  );

  const tableOptions = useMemo(() => {
    const schemas = schemaQuery.data?.schemas ?? [];
    const filter =
      selectedSchemas && selectedSchemas.length > 0
        ? new Set(selectedSchemas)
        : null;
    const seen = new Set<string>();
    const opts: { value: string; label: string }[] = [];
    for (const s of schemas) {
      if (filter && !filter.has(s.name)) continue;
      for (const tb of s.tables) {
        if (seen.has(tb.name)) continue;
        seen.add(tb.name);
        opts.push({ value: tb.name, label: tb.name });
      }
    }
    return opts;
  }, [schemaQuery.data, selectedSchemas]);

  // Deny entries are schema-qualified: a bare name would deny that table in every schema.
  const deniedTableOptions = useMemo(() => {
    const schemas = schemaQuery.data?.schemas ?? [];
    const filter =
      selectedSchemas && selectedSchemas.length > 0 ? new Set(selectedSchemas) : null;
    return schemas
      .filter((s) => !filter || filter.has(s.name))
      .flatMap((s) =>
        s.tables.map((tb) => ({ value: `${s.name}.${tb.name}`, label: `${s.name}.${tb.name}` })),
      );
  }, [schemaQuery.data, selectedSchemas]);

  const denyListRule = (
    max: number,
    isValid: (entry: string) => boolean,
    messages: { tooMany: string; blank: string; invalid: string },
  ) => ({
    validator: (_rule: unknown, value: string[] | undefined) => {
      const entries = value ?? [];
      if (entries.length > max) {
        return Promise.reject(new Error(messages.tooMany));
      }
      if (hasBlankEntry(entries)) {
        return Promise.reject(new Error(messages.blank));
      }
      if (entries.some((entry) => !isValid(entry))) {
        return Promise.reject(new Error(messages.invalid));
      }
      return Promise.resolve();
    },
  });

  const restrictedColumnOptions = useMemo(
    () => flattenSchemaToColumns(schemaQuery.data?.schemas ?? []),
    [schemaQuery.data],
  );

  const grantMutation = useMutation<
    DatasourcePermission | DatasourceGroupPermission,
    Error,
    GrantFormValues
  >({
    mutationFn: (values: GrantFormValues) => {
      const shared = {
        can_read: values.can_read,
        can_write: values.can_write,
        can_ddl: values.can_ddl,
        can_break_glass: values.can_break_glass,
        row_limit_override:
          typeof values.row_limit_override === 'number' ? values.row_limit_override : null,
        bytes_scanned_limit_override:
          supportsBytesCap(dbType) && typeof values.bytes_scanned_limit_override === 'number'
            ? values.bytes_scanned_limit_override
            : null,
        allowed_schemas:
          values.allowed_schemas && values.allowed_schemas.length > 0
            ? values.allowed_schemas
            : null,
        allowed_tables:
          values.allowed_tables && values.allowed_tables.length > 0
            ? values.allowed_tables
            : null,
        restricted_columns:
          values.restricted_columns && values.restricted_columns.length > 0
            ? values.restricted_columns
            : null,
        denied_columns:
          values.denied_columns && values.denied_columns.length > 0
            ? values.denied_columns
            : null,
        denied_schemas:
          values.denied_schemas && values.denied_schemas.length > 0
            ? values.denied_schemas
            : null,
        denied_tables:
          values.denied_tables && values.denied_tables.length > 0 ? values.denied_tables : null,
        denied_shapes: deniedShapesPayload(values.denied_shapes),
        expires_at: values.expires_at ? values.expires_at.toISOString() : null,
      };
      if (values.target === 'group') {
        const payload: CreateGroupPermissionInput = { group_id: values.group_id!, ...shared };
        return grantGroupPermission(dsId, payload);
      }
      const payload: CreatePermissionInput = { user_id: values.user_id!, ...shared };
      return grantPermission(dsId, payload);
    },
    onSuccess: (_data, values) => {
      void queryClient.invalidateQueries({
        queryKey:
          values.target === 'group'
            ? datasourceKeys.groupPermissions(dsId)
            : datasourceKeys.permissions(dsId),
      });
      message.success(t('datasources.settings.grant_success'));
      onClose();
    },
    onError: (err) => {
      showApiError(message, err, datasourceGrantErrorMessage);
    },
  });

  const onFinish = (values: GrantFormValues) => {
    if (!values.can_read && !values.can_write && !values.can_ddl) {
      message.error(t('datasources.settings.grant_at_least_one_perm'));
      return;
    }
    if (values.can_break_glass && !values.expires_at) {
      message.warning(t('datasources.settings.grant_break_glass_no_expiry_hint'));
    }
    grantMutation.mutate(values);
  };

  return (
    <Modal
      open={open}
      title={t('datasources.settings.grant_modal_title')}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('datasources.settings.grant_submit')}
      cancelText={t('common.cancel')}
      confirmLoading={grantMutation.isPending}
      destroyOnHidden
      width={520}
    >
      <Form<GrantFormValues>
        form={form}
        name="datasource-grant"
        layout="vertical"
        initialValues={{
          target: 'user',
          can_read: true,
          can_write: false,
          can_ddl: false,
          can_break_glass: false,
        }}
        onFinish={onFinish}
      >
        <Form.Item name="target" label={t('datasources.settings.grant_target_label')}>
          <Segmented<GrantTarget>
            block
            options={[
              { value: 'user', label: t('datasources.settings.grant_target_user') },
              { value: 'group', label: t('datasources.settings.grant_target_group') },
            ]}
          />
        </Form.Item>
        {target === 'group' ? (
          <Form.Item
            name="group_id"
            label={t('datasources.settings.grant_group_label')}
            rules={[
              { required: true, message: t('datasources.settings.grant_group_required') },
            ]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('datasources.settings.grant_group_placeholder')}
              loading={groupsQuery.isLoading}
              notFoundContent={
                groupsQuery.isLoading
                  ? t('datasources.settings.grant_user_loading')
                  : t('datasources.settings.grant_group_empty')
              }
              options={eligibleGroups.map((g) => ({
                value: g.id,
                label: g.name,
              }))}
            />
          </Form.Item>
        ) : (
          <Form.Item
            name="user_id"
            label={t('datasources.settings.grant_user_label')}
            rules={[
              { required: true, message: t('datasources.settings.grant_user_required') },
            ]}
          >
            <Select<string>
              showSearch={{ optionFilterProp: 'label' }}
              placeholder={t('datasources.settings.grant_user_placeholder')}
              loading={usersQuery.isLoading}
              notFoundContent={
                usersQuery.isLoading
                  ? t('datasources.settings.grant_user_loading')
                  : t('datasources.settings.grant_user_empty')
              }
              options={userSelectOptions(eligible)}
              optionRender={renderUserOption}
            />
          </Form.Item>
        )}
        <div className="u-grid u-gap-4 u-cols-3">
          <Form.Item
            name="can_read"
            label={t('datasources.settings.grant_perm_read_label')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
          <Form.Item
            name="can_write"
            label={t('datasources.settings.grant_perm_write_label')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
          <Form.Item
            name="can_ddl"
            label={t('datasources.settings.grant_perm_ddl_label')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
        </div>
        <Form.Item
          name="can_break_glass"
          label={t('datasources.settings.grant_perm_break_glass_label')}
          extra={t('datasources.settings.grant_perm_break_glass_help')}
          valuePropName="checked"
        >
          <Switch />
        </Form.Item>
        <Form.Item
          name="row_limit_override"
          label={t('datasources.settings.grant_row_limit_label')}
          extra={t('datasources.settings.grant_row_limit_help')}
          validateStatus={rowLimitHasNoEffect ? 'warning' : undefined}
          help={
            rowLimitHasNoEffect ? (
              <span data-testid="grant-row-limit-no-effect">
                {t('datasources.settings.grant_row_limit_no_effect', {
                  cap: fmtNum(maxRowsPerQuery),
                })}
              </span>
            ) : undefined
          }
          rules={[
            {
              type: 'number',
              min: 1,
              message: t('datasources.settings.grant_row_limit_min'),
            },
          ]}
        >
          <InputNumber
            min={1}
            className="u-w-full"
            placeholder={t('datasources.settings.grant_row_limit_placeholder')}
          />
        </Form.Item>
        {supportsBytesCap(dbType) && (
          <Form.Item
            name="bytes_scanned_limit_override"
            label={t('datasources.settings.grant_bytes_cap_label')}
            extra={t('datasources.settings.grant_bytes_cap_help')}
            rules={[
              {
                type: 'number',
                min: BYTES_CAP_MIN,
                message: t('datasources.settings.grant_bytes_cap_min'),
              },
            ]}
          >
            <BytesInput placeholder={t('datasources.settings.grant_bytes_cap_placeholder')} />
          </Form.Item>
        )}
        <Form.Item
          name="allowed_schemas"
          label={t('datasources.settings.grant_schemas_label')}
          extra={t('datasources.settings.grant_schemas_help')}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_schemas_placeholder')}
            loading={schemaQuery.isLoading}
            options={schemaOptions}
            showSearch={{ optionFilterProp: 'label' }}
          />
        </Form.Item>
        <Form.Item
          name="allowed_tables"
          label={t('datasources.settings.grant_tables_label')}
          extra={t('datasources.settings.grant_tables_help')}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_tables_placeholder')}
            loading={schemaQuery.isLoading}
            options={tableOptions}
            showSearch={{ optionFilterProp: 'label' }}
          />
        </Form.Item>
        <Form.Item
          name="denied_schemas"
          label={t('datasources.settings.grant_denied_schemas_label')}
          extra={t('datasources.settings.grant_denied_schemas_help')}
          rules={[
            denyListRule(DENIED_SCHEMAS_MAX, isValidDeniedSchema, {
              tooMany: t('datasources.settings.grant_denied_schemas_too_many'),
              blank: t('datasources.settings.grant_denied_schemas_blank'),
              invalid: t('datasources.settings.grant_denied_schemas_invalid'),
            }),
          ]}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_denied_schemas_placeholder')}
            loading={schemaQuery.isLoading}
            options={schemaOptions}
            showSearch={{ optionFilterProp: 'label' }}
            allowClear
          />
        </Form.Item>
        <Form.Item
          name="denied_tables"
          label={t('datasources.settings.grant_denied_tables_label')}
          extra={t('datasources.settings.grant_denied_tables_help')}
          rules={[
            denyListRule(DENIED_TABLES_MAX, isValidDeniedTable, {
              tooMany: t('datasources.settings.grant_denied_tables_too_many'),
              blank: t('datasources.settings.grant_denied_tables_blank'),
              invalid: t('datasources.settings.grant_denied_tables_invalid'),
            }),
          ]}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_denied_tables_placeholder')}
            loading={schemaQuery.isLoading}
            options={deniedTableOptions}
            showSearch={{ optionFilterProp: 'label' }}
            allowClear
          />
        </Form.Item>
        <Form.Item
          name="restricted_columns"
          label={t('datasources.settings.grant_columns_label')}
          extra={t('datasources.settings.grant_columns_help')}
        >
          <Select
            mode="tags"
            tokenSeparators={[',', ' ']}
            placeholder={t('datasources.settings.grant_columns_placeholder')}
            loading={schemaQuery.isLoading}
            options={restrictedColumnOptions}
            showSearch={{ optionFilterProp: 'label' }}
            allowClear
          />
        </Form.Item>
        {supportsDeniedColumns(dbType) && (
          <Form.Item
            name="denied_columns"
            label={t('datasources.settings.grant_denied_columns_label')}
            extra={t('datasources.settings.grant_denied_columns_help')}
            rules={[
              {
                validator: (_rule, value: string[] | undefined) => {
                  const entries = value ?? [];
                  if (entries.length > DENIED_COLUMNS_MAX) {
                    return Promise.reject(
                      new Error(t('datasources.settings.grant_denied_columns_too_many')),
                    );
                  }
                  if (entries.some((entry) => !isQualifiedColumnRef(entry))) {
                    return Promise.reject(
                      new Error(t('datasources.settings.grant_denied_columns_invalid')),
                    );
                  }
                  return Promise.resolve();
                },
              },
            ]}
          >
            <Select
              mode="tags"
              tokenSeparators={[',', ' ']}
              placeholder={t('datasources.settings.grant_denied_columns_placeholder')}
              loading={schemaQuery.isLoading}
              options={restrictedColumnOptions}
              showSearch={{ optionFilterProp: 'label' }}
              allowClear
            />
          </Form.Item>
        )}
        {supportsDeniedShapes(dbType) && (
          <Form.Item
            name="denied_shapes"
            label={t('datasources.settings.grant_denied_shapes_label')}
            extra={t('datasources.settings.grant_denied_shapes_help')}
            rules={[
              {
                type: 'array',
                max: DENIED_SHAPES_MAX,
                message: t('datasources.settings.grant_denied_shapes_too_many'),
              },
            ]}
          >
            <Select
              mode="multiple"
              placeholder={t('datasources.settings.grant_denied_shapes_placeholder')}
              options={enumOptions(QUERY_SHAPES, queryShapeLabel, t)}
              allowClear
            />
          </Form.Item>
        )}
        <Form.Item
          name="expires_at"
          label={t('datasources.settings.grant_expires_label')}
          extra={t('datasources.settings.grant_expires_help')}
          rules={[
            {
              validator: (_rule, value: Dayjs | null | undefined) => {
                if (value && value.isBefore(dayjs())) {
                  return Promise.reject(
                    new Error(t('datasources.settings.grant_expires_future')),
                  );
                }
                return Promise.resolve();
              },
            },
          ]}
        >
          <DatePicker
            showTime
            className="u-w-full"
            placeholder={t('datasources.settings.grant_expires_placeholder')}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}
