import { Alert, App, Form, Modal } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useDirtyClose } from '@/components/layout';
import { apiConnectorKeys, rotateApiConnectorCredentials } from '@/api/apiConnectors';
import { buildCredentialsPayload, buildMtlsPayload } from '@/utils/connectorCredentials';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { ConnectorCredentialFields } from './ConnectorCredentialFields';
import { Oauth2ConnectorFields } from './Oauth2ConnectorFields';
import type { ApiConnector, RotateApiConnectorCredentialsInput } from '@/types/api';

interface RotateCredentialsModalProps {
  connector: ApiConnector;
  open: boolean;
  onClose: () => void;
}

interface RotateFormValues {
  credentials?: Record<string, string>;
  oauth2_client_secret?: string;
  oauth2_refresh_token?: string;
  oauth2_password?: string;
  mtls_client_cert_pem?: string;
  mtls_client_key?: string;
}

function nonBlank(value: string | undefined): string | undefined {
  return value && value.trim() ? value : undefined;
}

/** Builds the rotate body from the form: only secrets that were actually typed. */
export function toRotateInput(
  connector: Pick<ApiConnector, 'auth_method'>,
  values: RotateFormValues,
): RotateApiConnectorCredentialsInput {
  const input: RotateApiConnectorCredentialsInput = {
    credentials: buildCredentialsPayload(connector.auth_method, values.credentials),
    oauth2_client_secret: nonBlank(values.oauth2_client_secret),
    oauth2_refresh_token: nonBlank(values.oauth2_refresh_token),
    oauth2_password: nonBlank(values.oauth2_password),
    ...buildMtlsPayload(values.mtls_client_cert_pem, values.mtls_client_key),
  };
  return Object.fromEntries(
    Object.entries(input).filter(([, v]) => v !== undefined),
  ) as RotateApiConnectorCredentialsInput;
}

/**
 * Replaces a connector's secrets in one step (#1019): the secret fields of its stored auth method
 * only, sent to `POST /api-connectors/{id}/rotate-credentials`, which restamps the credential age.
 */
export function RotateCredentialsModal({ connector, open, onClose }: RotateCredentialsModalProps) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<RotateFormValues>();
  const guard = useDirtyClose(open);
  const mutation = useMutation({
    mutationFn: (input: RotateApiConnectorCredentialsInput) =>
      rotateApiConnectorCredentials(connector.id, input),
    onSuccess: () => {
      message.success(t('apiGov.connectors.credentialFields.rotated'));
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.detail(connector.id) });
      queryClient.invalidateQueries({ queryKey: apiConnectorKeys.lists() });
      form.resetFields();
      onClose();
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });
  const isOauth2 = connector.auth_method === 'OAUTH2_CLIENT_CREDENTIALS';
  return (
    <Modal
      title={t('apiGov.connectors.credentialFields.rotateTitle')}
      open={open}
      destroyOnHidden
      onCancel={() => guard.close(onClose)}
      onOk={() => form.submit()}
      okText={t('apiGov.connectors.credentialFields.rotateSubmit')}
      confirmLoading={mutation.isPending}
    >
      <Alert type="info" showIcon className="u-mb-4" title={t('apiGov.connectors.credentialFields.rotateIntro')} />
      <Form<RotateFormValues>
        form={form}
        // Prefixes the field ids so they never collide with the settings form behind the modal.
        name="rotate-credentials"
        layout="vertical"
        preserve={false}
        onValuesChange={guard.markDirty}
        onFinish={(values) => {
          const input = toRotateInput(connector, values);
          if (Object.keys(input).length === 0) {
            message.warning(t('apiGov.connectors.credentialFields.rotateEmpty'));
            return;
          }
          mutation.mutate(input);
        }}
      >
        {isOauth2 ? (
          <Oauth2ConnectorFields mode="rotate" grantType={connector.oauth2_grant_type} />
        ) : (
          <ConnectorCredentialFields mode="rotate" authMethod={connector.auth_method} />
        )}
      </Form>
    </Modal>
  );
}
