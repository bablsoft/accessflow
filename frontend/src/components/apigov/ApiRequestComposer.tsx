import { Button, Input, Radio, Segmented, Space, Tabs, Upload } from 'antd';
import { DeleteOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';
import { Tooltip } from 'antd';
import type { ApiBodyType, ApiConnectorVariableSummary } from '@/types/api';
import { apiVariableKindLabel } from '@/utils/enumLabels';
import { KeyValueEditor } from './KeyValueEditor';
import { API_BODY_TYPES, apiBodyTypeLabel } from '@/utils/enumLabels';
import {
  MAX_BODY_BYTES,
  fileToBase64,
  type ApiRequestComposition,
  type FormFieldRow,
} from '@/utils/apiRequestComposition';

interface Props {
  value: ApiRequestComposition;
  onChange: (next: ApiRequestComposition) => void;
  defaultHeaders: Record<string, string>;
  onTooLarge: () => void;
  /**
   * The connector's dynamic variables (AF-613). Drives the Variables tab, which only appears when
   * at least one variable exists or the call already carries an override. Omit it where
   * per-request overrides do not apply.
   */
  connectorVariables?: ApiConnectorVariableSummary[];
}

export function ApiRequestComposer({
  value,
  onChange,
  defaultHeaders,
  onTooLarge,
  connectorVariables: variables,
}: Props) {
  const { t } = useTranslation();
  const patch = (p: Partial<ApiRequestComposition>) => onChange({ ...value, ...p });

  const defaultHeaderPairs = Object.entries(defaultHeaders).map(([key, v]) => ({ key, value: v }));
  const connectorVariables = variables ?? [];
  // A resubmitted call may carry an override that is no longer allowed. The server refuses it, so
  // it must stay visible for the user to remove.
  const hasOverrides = variables != null && value.variableOverrides.length > 0;
  const showOverrides = hasOverrides || connectorVariables.some((v) => v.overridable);

  const updateFormField = (index: number, p: Partial<FormFieldRow>) =>
    patch({ formFields: value.formFields.map((f, i) => (i === index ? { ...f, ...p } : f)) });

  const readFile = async (file: File, apply: (base64: string) => void) => {
    if (file.size > MAX_BODY_BYTES) {
      onTooLarge();
      return false;
    }
    apply(await fileToBase64(file));
    return false;
  };

  const bodyTab = (
    <div className="u-flex u-col u-gap-3">
      <Radio.Group
        value={value.bodyType}
        onChange={(e) => patch({ bodyType: e.target.value as ApiBodyType })}
        optionType="button"
        buttonStyle="solid"
        options={API_BODY_TYPES.map((b) => ({ value: b, label: apiBodyTypeLabel(t, b) }))}
      />
      {value.bodyType === 'RAW' && (
        <>
          <Input
            value={value.contentType}
            onChange={(e) => patch({ contentType: e.target.value })}
            aria-label={t('apiGov.editor.contentType')}
            placeholder={t('apiGov.editor.contentType')}
          />
          <Input.TextArea rows={8} value={value.rawBody} onChange={(e) => patch({ rawBody: e.target.value })} />
        </>
      )}
      {value.bodyType === 'FORM_URLENCODED' && (
        <KeyValueEditor
          pairs={value.formFields.map((f) => ({ key: f.key, value: f.value }))}
          onChange={(pairs) =>
            patch({ formFields: pairs.map((p) => ({ key: p.key, type: 'TEXT', value: p.value })) })
          }
        />
      )}
      {value.bodyType === 'FORM_DATA' && (
        <div className="u-flex u-col u-gap-2">
          {value.formFields.map((field, index) => (
            <Space key={index} align="start">
              <Input
                className="u-w-md"
                value={field.key}
                placeholder={t('apiGov.editor.keyPlaceholder')}
                aria-label={t('apiGov.editor.keyPlaceholder')}
                onChange={(e) => updateFormField(index, { key: e.target.value })}
              />
              <Segmented
                value={field.type}
                onChange={(v) => updateFormField(index, { type: v as 'TEXT' | 'FILE', value: '' })}
                options={[
                  { value: 'TEXT', label: t('apiGov.editor.fieldTypeText') },
                  { value: 'FILE', label: t('apiGov.editor.fieldTypeFile') },
                ]}
              />
              {field.type === 'TEXT' ? (
                <Input
                  className="u-w-lg"
                  value={field.value}
                  placeholder={t('apiGov.editor.valuePlaceholder')}
                  aria-label={t('apiGov.editor.valuePlaceholder')}
                  onChange={(e) => updateFormField(index, { value: e.target.value })}
                />
              ) : (
                <Upload
                  maxCount={1}
                  showUploadList={false}
                  beforeUpload={(file) =>
                    readFile(file, (base64) =>
                      updateFormField(index, {
                        value: base64,
                        filename: file.name,
                        content_type: file.type || 'application/octet-stream',
                      }),
                    )
                  }
                >
                  <Button icon={<UploadOutlined />}>{field.filename ?? t('apiGov.editor.chooseFile')}</Button>
                </Upload>
              )}
              <Button
                icon={<DeleteOutlined />}
                aria-label={t('common.remove')}
                onClick={() => patch({ formFields: value.formFields.filter((_, i) => i !== index) })}
              />
            </Space>
          ))}
          <Button
            icon={<PlusOutlined />}
            className="u-self-start"
            onClick={() =>
              patch({ formFields: [...value.formFields, { key: '', type: 'TEXT', value: '' }] })
            }
          >
            {t('apiGov.editor.addRow')}
          </Button>
        </div>
      )}
      {value.bodyType === 'BINARY' && (
        <Upload
          maxCount={1}
          showUploadList={false}
          beforeUpload={(file) =>
            readFile(file, (base64) =>
              patch({
                binaryBase64: base64,
                binaryFilename: file.name,
                contentType: file.type || 'application/octet-stream',
              }),
            )
          }
        >
          <Button icon={<UploadOutlined />}>
            {value.binaryFilename ?? t('apiGov.editor.binaryFile')}
          </Button>
        </Upload>
      )}
    </div>
  );

  return (
    <Tabs
      items={[
        {
          key: 'params',
          label: t('apiGov.editor.tabParams'),
          children: <KeyValueEditor pairs={value.queryParams} onChange={(p) => patch({ queryParams: p })} />,
        },
        {
          key: 'headers',
          label: t('apiGov.editor.tabHeaders'),
          children: (
            <div className="u-flex u-col u-gap-3">
              <KeyValueEditor pairs={value.headers} onChange={(p) => patch({ headers: p })} />
              {defaultHeaderPairs.length > 0 && (
                <div>
                  <div className="muted u-mb-1">
                    {t('apiGov.editor.defaultHeaders')} · {t('apiGov.editor.defaultHeadersHint')}
                  </div>
                  <KeyValueEditor pairs={defaultHeaderPairs} onChange={() => undefined} disabled />
                </div>
              )}
            </div>
          ),
        },
        { key: 'body', label: t('apiGov.editor.tabBody'), children: bodyTab },
        ...(connectorVariables.length > 0 || hasOverrides
          ? [
              {
                key: 'variables',
                label: t('apiGov.editor.tabVariables'),
                children: (
                  <div className="u-flex u-col u-gap-3">
                    <div className="muted">{t('apiGov.editor.variablesHint')}</div>
                    {showOverrides ? (
                      <div>
                        <div className="muted u-mb-1">
                          {t('apiGov.editor.variableOverrides')} ·{' '}
                          {t('apiGov.editor.variableOverridesHint')}
                        </div>
                        <KeyValueEditor
                          pairs={value.variableOverrides}
                          onChange={(p) => patch({ variableOverrides: p })}
                        />
                      </div>
                    ) : (
                      <div className="muted">{t('apiGov.editor.noOverridableVariables')}</div>
                    )}
                    {connectorVariables.length > 0 && (
                      <div>
                        <div className="muted u-mb-1">
                          {t('apiGov.editor.availableVariables')}
                        </div>
                        <div className="u-flex u-wrap u-gap-2">
                          {connectorVariables.map((v) => (
                            <Tooltip key={v.name} title={v.description ?? undefined}>
                              <StatusTag tone={v.overridable ? 'info' : 'neutral'}>
                                <span className="mono">{`{{${v.name}}}`}</span>{' '}
                                {apiVariableKindLabel(t, v.kind)}
                              </StatusTag>
                            </Tooltip>
                          ))}
                        </div>
                      </div>
                    )}
                  </div>
                ),
              },
            ]
          : []),
      ]}
    />
  );
}
