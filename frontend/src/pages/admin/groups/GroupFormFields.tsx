import { Form, Input, Switch } from 'antd';
import { useTranslation } from 'react-i18next';

/** The fields shared by the create and edit dialogs of a user group. */
export function GroupFormFields() {
  const { t } = useTranslation();
  return (
    <>
      <Form.Item
        name="name"
        label={t('admin.groups.fields.name')}
        rules={[
          { required: true, message: t('admin.groups.validation.name_required') },
          { min: 1, max: 128, message: t('admin.groups.validation.name_size') },
        ]}
      >
        <Input maxLength={128} autoFocus />
      </Form.Item>
      <Form.Item
        name="description"
        label={t('admin.groups.fields.description')}
        rules={[{ max: 512, message: t('admin.groups.validation.description_size') }]}
      >
        <Input.TextArea maxLength={512} rows={3} />
      </Form.Item>
      <Form.Item
        name="default_for_new_users"
        label={t('admin.groups.default_label')}
        extra={t('admin.groups.default_hint')}
        valuePropName="checked"
      >
        <Switch />
      </Form.Item>
    </>
  );
}
