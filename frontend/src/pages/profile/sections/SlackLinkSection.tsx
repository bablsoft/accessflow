import { useState } from 'react';
import { Alert, App, Button, Skeleton, Space, Typography } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';
import {
  createSlackLinkCode,
  getSlackLinkStatus,
  slackLinkKeys,
  unlinkSlack,
} from '@/api/slack';
import { notificationPreferenceKeys } from '@/api/notificationPreferences';
import { Popconfirm } from '@/components/common/Popconfirm';
import type { SlackLinkCode } from '@/types/api';
import { profileErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';

export function SlackLinkSection() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [issued, setIssued] = useState<SlackLinkCode | null>(null);

  const statusQuery = useQuery({
    queryKey: slackLinkKeys.status(),
    queryFn: getSlackLinkStatus,
  });

  const generateMutation = useMutation({
    mutationFn: createSlackLinkCode,
    onSuccess: (code) => setIssued(code),
    onError: (err) => showApiError(message, err, profileErrorMessage),
  });

  const unlinkMutation = useMutation({
    mutationFn: unlinkSlack,
    onSuccess: () => {
      setIssued(null);
      void queryClient.invalidateQueries({ queryKey: slackLinkKeys.all });
      // Slack messages can no longer be delivered, so the notification settings drop their column.
      void queryClient.invalidateQueries({ queryKey: notificationPreferenceKeys.all });
      message.success(t('profile.slack.unlink_success'));
    },
    onError: (err) => showApiError(message, err, profileErrorMessage),
  });

  if (statusQuery.isLoading) {
    return <Skeleton active />;
  }

  if (statusQuery.data?.linked) {
    return (
      <Space orientation="vertical" size="middle" className="u-w-full">
        <Typography.Text>
          {t('profile.slack.linked_as')}{' '}
          <StatusTag tone="success">{statusQuery.data.slack_user_id}</StatusTag>
        </Typography.Text>
        <Popconfirm
          title={t('profile.slack.unlink_confirm')}
          okText={t('profile.slack.unlink')}
          cancelText={t('common.cancel')}
          onConfirm={() => unlinkMutation.mutate()}
        >
          <Button danger loading={unlinkMutation.isPending}>
            {t('profile.slack.unlink')}
          </Button>
        </Popconfirm>
      </Space>
    );
  }

  return (
    <Space orientation="vertical" size="middle" className="u-w-full">
      <Typography.Text type="secondary">{t('profile.slack.description')}</Typography.Text>
      {issued ? (
        <Alert
          type="success"
          showIcon
          title={t('profile.slack.code_ready')}
          description={
            <Space orientation="vertical" className="u-w-full">
              <Typography.Paragraph copyable={{ text: `/accessflow link ${issued.code}` }} code
                className="u-mb-0 u-break-all">
                /accessflow link {issued.code}
              </Typography.Paragraph>
              <Typography.Text type="secondary">{t('profile.slack.code_instructions')}</Typography.Text>
            </Space>
          }
        />
      ) : (
        <Button type="primary" loading={generateMutation.isPending}
          onClick={() => generateMutation.mutate()}>
          {t('profile.slack.generate_code')}
        </Button>
      )}
    </Space>
  );
}
