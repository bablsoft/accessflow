import { useMemo, useState } from 'react';
import { App } from 'antd';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { apiConnectorKeys, listApiOperations } from '@/api/apiConnectors';
import { analyzeApiCall, generateApiCall } from '@/api/apiRequests';
import { compositionToSubmit, type ApiRequestComposition } from '@/utils/apiRequestComposition';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { ApiAiPreview, ApiConnector, ApiOperation } from '@/types/api';

/** The controlled slice of an API call being authored (host owns it; #559). */
export interface ApiAuthoringValue {
  operationId: string | null;
  verb: string;
  requestPath: string;
  composition: ApiRequestComposition;
}

export interface UseApiAuthoringArgs {
  connector: ApiConnector | null;
  value: ApiAuthoringValue;
  onChange: (next: ApiAuthoringValue) => void;
}

/**
 * Transient API-authoring state shared by the standalone API Editor and the group-builder member
 * drawer (#559): the connector's operation catalog (auto-filling verb/path on pick), the AI risk
 * preview, and the text-to-API draft generator. The host stays in charge of connector selection
 * and submission concerns.
 */
export interface ApiAuthoring {
  operations: ApiOperation[];
  selectOperation: (operationId: string | undefined) => void;
  analyzing: boolean;
  preview: ApiAiPreview | null;
  /** A connector is picked and AI is set up for it. */
  canAnalyze: boolean;
  analyze: () => void;
  canTextToApi: boolean;
  prompt: string;
  setPrompt: (prompt: string) => void;
  generating: boolean;
  generate: () => void;
}

export function useApiAuthoring({ connector, value, onChange }: UseApiAuthoringArgs): ApiAuthoring {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const [prompt, setPrompt] = useState('');

  const operationsQuery = useQuery({
    queryKey: connector ? apiConnectorKeys.operations(connector.id) : ['api-operations', 'none'],
    queryFn: () => listApiOperations(connector!.id),
    enabled: !!connector?.schema_present,
  });

  const operations = useMemo(
    () =>
      [...(operationsQuery.data ?? [])].sort(
        (a, b) => a.verb.localeCompare(b.verb) || a.path.localeCompare(b.path),
      ),
    [operationsQuery.data],
  );

  const analyzeMutation = useMutation({
    mutationFn: (connectorId: string) =>
      analyzeApiCall({
        connector_id: connectorId,
        operation_id: value.operationId,
        verb: value.verb,
        request_path: value.requestPath,
        request_body: compositionToSubmit(value.composition).request_body,
      }),
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  const generateMutation = useMutation({
    mutationFn: () => generateApiCall({ connector_id: connector!.id, prompt }),
    onSuccess: (result) => {
      onChange({
        ...value,
        composition: { ...value.composition, bodyType: 'RAW', rawBody: result.draft },
      });
      message.success(t('apiGov.editor.generated'));
    },
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('apiGov.error'))),
  });

  // The server omits null fields, so an unbound connector has no ai_config_id at all.
  const hasAiConfig = connector?.ai_config_id != null;

  return {
    operations,
    selectOperation: (operationId) => {
      const op = operations.find((o) => o.operation_id === operationId);
      onChange({
        ...value,
        operationId: operationId ?? null,
        // Only a REST operation has a path of its own. GraphQL and SOAP serve every operation from
        // the connector's base URL, and a call naming one must go there.
        ...(op
          ? {
              verb: op.verb,
              requestPath:
                connector?.protocol === 'GRAPHQL' || connector?.protocol === 'SOAP'
                  ? connector.base_url
                  : op.path,
            }
          : {}),
      });
    },
    analyzing: analyzeMutation.isPending,
    // A preview belongs to the connector it was run on, never to the one picked afterwards.
    preview: (analyzeMutation.variables === connector?.id && analyzeMutation.data) || null,
    canAnalyze: !!connector?.ai_analysis_enabled && hasAiConfig,
    analyze: () => {
      if (connector) analyzeMutation.mutate(connector.id);
    },
    canTextToApi:
      !!connector?.text_to_api_enabled && !!connector?.schema_present && hasAiConfig,
    prompt,
    setPrompt,
    generating: generateMutation.isPending,
    generate: () => generateMutation.mutate(),
  };
}
