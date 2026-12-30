import { Checkbox, Form, Input, Modal } from 'antd';
import { useTranslation } from 'react-i18next';

const FORM_NAME = 'saved-view';
/** The server's limit. */
const NAME_MAX = 80;

export interface SaveViewValues {
  name: string;
  make_default?: boolean;
}

interface SaveViewModalProps {
  /** `rename` asks for the name only. */
  mode: 'create' | 'rename';
  open: boolean;
  initialName?: string;
  saving: boolean;
  onSubmit: (values: SaveViewValues) => void;
  onCancel: () => void;
  afterClose: () => void;
}

/** Asks for the name of a saved view (#1507). It stays open until the caller closes it. */
export function SaveViewModal({
  mode,
  open,
  initialName = '',
  saving,
  onSubmit,
  onCancel,
  afterClose,
}: SaveViewModalProps) {
  const { t } = useTranslation();
  return (
    <Modal
      title={t(mode === 'create' ? 'lists.views.save_as' : 'lists.views.rename')}
      open={open}
      destroyOnHidden
      afterClose={afterClose}
      onCancel={() => {
        if (!saving) onCancel();
      }}
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      okButtonProps={{ htmlType: 'submit', form: FORM_NAME, loading: saving }}
    >
      {/* Named, or its field ids would clash with those of another form on the page. */}
      <Form<SaveViewValues>
        name={FORM_NAME}
        layout="vertical"
        initialValues={{ name: initialName, make_default: false }}
        onFinish={({ name, ...rest }) => {
          if (!saving) onSubmit({ ...rest, name: name.trim() });
        }}
      >
        <Form.Item
          name="name"
          label={t('lists.views.name_label')}
          rules={[
            { required: true, whitespace: true, message: t('lists.views.name_required') },
            { max: NAME_MAX, message: t('lists.views.name_max', { max: NAME_MAX }) },
          ]}
        >
          <Input autoFocus autoComplete="off" />
        </Form.Item>
        {mode === 'create' && (
          <Form.Item name="make_default" valuePropName="checked" noStyle>
            <Checkbox>{t('lists.views.make_default')}</Checkbox>
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
