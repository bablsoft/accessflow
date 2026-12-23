import { Alert, App, Checkbox, Form, Input, Modal, Select } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { apiCallTemplateKeys, createApiCallTemplate } from '@/api/apiCallTemplates';
import { useDirtyClose } from '@/components/layout';
import { compositionToTemplate } from '@/utils/apiRequestComposition';
import {
  API_CALL_TEMPLATE_VISIBILITIES,
  apiCallTemplateVisibilityLabel,
  enumOptions,
} from '@/utils/enumLabels';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { ApiCallTemplateVisibility } from '@/types/api';
import type { ApiAuthoringValue } from './useApiAuthoring';

const MAX_NAME = 128;
const MAX_DESCRIPTION = 1000;
const MAX_TAGS = 10;
const MAX_TAG_LENGTH = 32;

interface SaveApiCallTemplateModalProps {
  open: boolean;
  onClose: () => void;
  connector: { id: string; name: string } | null;
  value: ApiAuthoringValue;
}

interface FormValues {
  name: string;
  description?: string;
  visibility: ApiCallTemplateVisibility;
  tags?: string[];
  pinned?: boolean;
}

/** Saves the call being authored as a reusable template (#978). */
export function SaveApiCallTemplateModal({
  open,
  onClose,
  connector,
  value,
}: SaveApiCallTemplateModalProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<FormValues>();
  const discardGuard = useDirtyClose(open);

  const saveMutation = useMutation({
    mutationFn: (values: FormValues) => {
      const pinnedConnector = values.pinned ? connector : null;
      return createApiCallTemplate({
        ...compositionToTemplate(value.composition),
        name: values.name.trim(),
        description: values.description?.trim() || null,
        tags: values.tags ?? [],
        visibility: values.visibility,
        connector_id: pinnedConnector?.id ?? null,
        // An operation only means something together with the connector it belongs to.
        operation_id: pinnedConnector ? value.operationId : null,
        verb: value.verb.trim(),
        request_path: value.requestPath,
      });
    },
    onSuccess: () => {
      message.success(t('apiGov.templates.saved'));
      void queryClient.invalidateQueries({ queryKey: apiCallTemplateKeys.lists() });
      onClose();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  return (
    <Modal
      open={open}
      title={t('apiGov.templates.saveTitle')}
      onCancel={() => {
        if (!saveMutation.isPending) discardGuard.close(onClose);
      }}
      onOk={() => form.submit()}
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      confirmLoading={saveMutation.isPending}
      destroyOnHidden
    >
      <Alert
        type="warning"
        showIcon
        className="u-mb-3"
        title={t('apiGov.templates.secretsWarning')}
        description={t('apiGov.templates.notStored')}
      />
      <Form<FormValues>
        form={form}
        name="api-call-template"
        layout="vertical"
        clearOnDestroy
        initialValues={{ visibility: 'PRIVATE', tags: [], pinned: true }}
        onValuesChange={discardGuard.markDirty}
        onFinish={(values) => saveMutation.mutate(values)}
      >
        <Form.Item
          name="name"
          label={t('apiGov.templates.name')}
          rules={[
            { required: true, whitespace: true, message: t('apiGov.templates.nameRequired') },
            { max: MAX_NAME, message: t('apiGov.templates.nameSize', { max: MAX_NAME }) },
          ]}
        >
          <Input maxLength={MAX_NAME} autoFocus placeholder={t('apiGov.templates.namePlaceholder')} />
        </Form.Item>
        <Form.Item
          name="description"
          label={t('apiGov.templates.description')}
          rules={[
            {
              max: MAX_DESCRIPTION,
              message: t('apiGov.templates.descriptionSize', { max: MAX_DESCRIPTION }),
            },
          ]}
        >
          <Input.TextArea rows={2} maxLength={MAX_DESCRIPTION} />
        </Form.Item>
        <Form.Item
          name="visibility"
          label={t('apiGov.templates.visibility')}
          extra={t('apiGov.templates.visibilityHint')}
          rules={[{ required: true, message: t('apiGov.templates.visibilityRequired') }]}
        >
          <Select options={enumOptions(API_CALL_TEMPLATE_VISIBILITIES, apiCallTemplateVisibilityLabel, t)} />
        </Form.Item>
        <Form.Item
          name="tags"
          label={t('apiGov.templates.tags')}
          rules={[
            {
              validator: (_rule, tags: string[] | undefined) => {
                if ((tags?.length ?? 0) > MAX_TAGS) {
                  return Promise.reject(new Error(t('apiGov.templates.tagsMax', { max: MAX_TAGS })));
                }
                if (tags?.some((tag) => tag.length > MAX_TAG_LENGTH)) {
                  return Promise.reject(
                    new Error(t('apiGov.templates.tagSize', { max: MAX_TAG_LENGTH })),
                  );
                }
                return Promise.resolve();
              },
            },
          ]}
        >
          <Select
            mode="tags"
            open={false}
            suffix={null}
            tokenSeparators={[',']}
            placeholder={t('apiGov.templates.tagsPlaceholder')}
          />
        </Form.Item>
        {connector && (
          <Form.Item
            name="pinned"
            valuePropName="checked"
            extra={t('apiGov.templates.pinHint')}
          >
            <Checkbox>{t('apiGov.templates.pin', { name: connector.name })}</Checkbox>
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
