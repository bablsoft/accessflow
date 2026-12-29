import { useEffect, useState } from 'react';
import { Alert, App, Button, Form, Input } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { meKeys, updateProfile } from '@/api/me';
import type { MeProfile } from '@/types/api';
import { apiErrorTraceId, profileErrorMessage } from '@/utils/apiErrors';
import { TraceIdFooter } from '@/components/common/TraceIdFooter';
import { useAuthStore } from '@/store/authStore';

interface DisplayNameFormValues {
  display_name: string;
}

interface DisplayNameFormProps {
  profile: MeProfile;
}

export function DisplayNameForm({ profile }: DisplayNameFormProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<DisplayNameFormValues>();
  const [error, setError] = useState<{ message: string; traceId?: string } | null>(null);
  const userId = useAuthStore((s) => s.user?.id);

  useEffect(() => {
    form.setFieldsValue({ display_name: profile.display_name });
  }, [profile.display_name, form]);

  const mutation = useMutation({
    mutationFn: (values: DisplayNameFormValues) =>
      updateProfile({ display_name: values.display_name }),
    onSuccess: (updated) => {
      setError(null);
      queryClient.invalidateQueries({ queryKey: meKeys.current });
      // Keep authStore.user in sync so Topbar reflects the new name. A save can finish after its
      // user signed out, so it must not touch whoever is signed in by then.
      const { user, patchUser } = useAuthStore.getState();
      if (user && user.id === userId) {
        patchUser({ display_name: updated.display_name });
      }
      message.success(t('profile.display_name.saved'));
    },
    onError: (err) => setError({ message: profileErrorMessage(err), traceId: apiErrorTraceId(err) }),
  });

  return (
    <Form<DisplayNameFormValues>
      form={form}
      layout="vertical"
      initialValues={{ display_name: profile.display_name }}
      onFinish={(values) => mutation.mutate(values)}
      disabled={mutation.isPending}
    >
      {error && (
        <Alert
          type="error"
          title={error.message}
          description={error.traceId ? <TraceIdFooter traceId={error.traceId} /> : undefined}
          className="u-mb-4"
          showIcon
          closable={{ closeIcon: true, onClose: () => setError(null) }}
        />
      )}
      <Form.Item
        name="display_name"
        label={t('profile.display_name.label')}
        rules={[
          { required: true, message: t('validation.display_name_required') },
          { max: 255, message: t('validation.field_max_255') },
        ]}
      >
        <Input placeholder={t('profile.display_name.placeholder')} autoComplete="name" />
      </Form.Item>
      <Button type="primary" htmlType="submit" loading={mutation.isPending}>
        {t('profile.display_name.save')}
      </Button>
    </Form>
  );
}
