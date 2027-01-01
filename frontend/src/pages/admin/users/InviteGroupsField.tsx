import { Button, Form, Select } from 'antd';
import type { UseQueryResult } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { apiErrorMessage } from '@/utils/apiErrors';
import type { UserGroup } from '@/types/api';
import { MAX_INVITE_GROUPS } from './bulkInviteParse';

interface InviteGroupsFieldProps {
  groupsQuery: UseQueryResult<UserGroup[]>;
}

/** The `group_ids` field of both invite forms, with the default groups named below it. */
export function InviteGroupsField({ groupsQuery }: InviteGroupsFieldProps) {
  const { t } = useTranslation();
  const groups = (groupsQuery.data ?? []).toSorted((a, b) => a.name.localeCompare(b.name));
  const defaultGroups = groups.filter((g) => g.default_for_new_users).map((g) => g.name);

  return (
    <Form.Item
      name="group_ids"
      label={t('admin.users.invitations.label_groups')}
      rules={[
        {
          type: 'array',
          max: MAX_INVITE_GROUPS,
          message: t('validation.invite.groups_max', { max: MAX_INVITE_GROUPS }),
        },
      ]}
      extra={
        groupsQuery.isError ? (
          <>
            <span>
              {t('admin.users.invitations.groups_load_error', {
                reason: apiErrorMessage(groupsQuery.error, () => t('errors.admin_generic')),
              })}
            </span>{' '}
            <Button
              type="link"
              size="small"
              loading={groupsQuery.isFetching}
              onClick={() => void groupsQuery.refetch()}
            >
              {t('common.retry')}
            </Button>
          </>
        ) : (
          defaultGroups.length > 0 &&
          t('admin.users.invitations.groups_default_hint', { groups: defaultGroups.join(', ') })
        )
      }
    >
      <Select<string[]>
        mode="multiple"
        allowClear
        showSearch={{ optionFilterProp: 'label' }}
        loading={groupsQuery.isLoading}
        placeholder={t('admin.users.invitations.groups_placeholder')}
        options={groups.map((g) => ({ value: g.id, label: g.name }))}
      />
    </Form.Item>
  );
}
