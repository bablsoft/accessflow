import { Alert, App, Button, Form, Modal } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  apiConnectorKeys,
  deleteOperationPagination,
  putOperationPagination,
} from '@/api/apiConnectors';
import { Popconfirm } from '@/components/common/Popconfirm';
import { useDirtyClose } from '@/components/layout';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { ApiOperation, ApiPaginationConfig } from '@/types/api';
import { ApiPaginationFields } from './ApiPaginationFields';
import {
  toPaginationConfig,
  toPaginationFormValues,
  type ApiPaginationFormValues,
} from './apiPaginationForm';

interface ApiOperationPaginationModalProps {
  connectorId: string;
  /** The operation to configure; null keeps the dialog closed. */
  operation: ApiOperation | null;
  onClose: () => void;
}

/** Sets or removes the pagination config of one operation (#980). */
export function ApiOperationPaginationModal({
  connectorId,
  operation,
  onClose,
}: ApiOperationPaginationModalProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<ApiPaginationFormValues>();
  const discardGuard = useDirtyClose(operation !== null);

  const onSaved = (text: string) => {
    message.success(text);
    void queryClient.invalidateQueries({ queryKey: apiConnectorKeys.operations(connectorId) });
    onClose();
  };
  const onError = (err: unknown) =>
    showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error')));

  const saveMutation = useMutation({
    mutationFn: ({ operationId, config }: { operationId: string; config: ApiPaginationConfig }) =>
      putOperationPagination(connectorId, operationId, config),
    onSuccess: () => onSaved(t('apiGov.pagination.saved')),
    onError,
  });
  const removeMutation = useMutation({
    mutationFn: (operationId: string) => deleteOperationPagination(connectorId, operationId),
    onSuccess: () => onSaved(t('apiGov.pagination.removed')),
    onError,
  });
  const busy = saveMutation.isPending || removeMutation.isPending;
  const close = () => {
    if (!busy) discardGuard.close(onClose);
  };

  return (
    <Modal
      open={operation !== null}
      title={t('apiGov.pagination.modalTitle')}
      onCancel={close}
      destroyOnHidden
      footer={
        operation && (
          <>
            {operation.pagination_source === 'OPERATION' && (
              <Popconfirm
                title={t('apiGov.pagination.removeConfirm')}
                description={t('apiGov.pagination.removeBody')}
                okText={t('common.remove')}
                cancelText={t('common.cancel')}
                onConfirm={() => removeMutation.mutate(operation.operation_id)}
              >
                <Button danger loading={removeMutation.isPending} disabled={saveMutation.isPending}>
                  {t('common.remove')}
                </Button>
              </Popconfirm>
            )}
            <Button onClick={close}>{t('common.cancel')}</Button>
            <Button
              type="primary"
              loading={saveMutation.isPending}
              disabled={removeMutation.isPending}
              onClick={() => form.submit()}
            >
              {t('common.save')}
            </Button>
          </>
        )
      }
    >
      {operation && (
        <>
          <p className="mono u-text-xs u-break-word">{operation.operation_id}</p>
          {operation.pagination_source === 'CONNECTOR' && (
            <Alert
              type="info"
              showIcon
              className="u-mb-3"
              title={t('apiGov.pagination.usesDefault')}
            />
          )}
          {operation.write && (
            <Alert
              type="warning"
              showIcon
              className="u-mb-3"
              title={t('apiGov.pagination.writeWarning')}
            />
          )}
          <Form<ApiPaginationFormValues>
            key={operation.operation_id}
            form={form}
            name="api-operation-pagination"
            layout="vertical"
            clearOnDestroy
            initialValues={toPaginationFormValues(operation.pagination)}
            onValuesChange={discardGuard.markDirty}
            onFinish={(values) => {
              const config = toPaginationConfig(values);
              if (config) saveMutation.mutate({ operationId: operation.operation_id, config });
            }}
          >
            <ApiPaginationFields />
          </Form>
        </>
      )}
    </Modal>
  );
}
