import { Form, Input, InputNumber, Select } from 'antd';
import type { Rule } from 'antd/es/form';
import { useTranslation } from 'react-i18next';
import { API_PAGINATION_STRATEGIES, apiPaginationStrategyLabel, enumOptions } from '@/utils/enumLabels';
import {
  MAX_PAGINATION_PAGE_SIZE,
  MAX_PAGINATION_TEXT,
  isDotPath,
  type ApiPaginationFormValues,
} from './apiPaginationForm';

interface ApiPaginationFieldsProps {
  /** Nests the fields under this key of the surrounding form. */
  prefix?: string;
  /** Offers "no pagination" by clearing the strategy. */
  optional?: boolean;
}

/** The pagination fields (#980), shared by the operation dialog and the connector default. */
export function ApiPaginationFields({ prefix, optional = false }: ApiPaginationFieldsProps) {
  const { t } = useTranslation();
  const form = Form.useFormInstance();
  const at = (field: keyof ApiPaginationFormValues) => (prefix ? [prefix, field] : [field]);
  const strategy = Form.useWatch(at('strategy'), form) as ApiPaginationFormValues['strategy'];

  const required: Rule = {
    required: true,
    whitespace: true,
    message: t('apiGov.pagination.required'),
  };
  const dotPath: Rule = {
    validator: (_rule, value: string | undefined) =>
      !value?.trim() || isDotPath(value)
        ? Promise.resolve()
        : Promise.reject(new Error(t('apiGov.pagination.pathInvalid'))),
  };
  const differsFromOffset: Rule = {
    validator: (_rule, value: string | undefined) => {
      const offset = form.getFieldValue(at('offset_param')) as string | undefined;
      return value?.trim() && value.trim() === offset?.trim()
        ? Promise.reject(new Error(t('apiGov.pagination.paramsEqual')))
        : Promise.resolve();
    },
  };

  return (
    <>
      <Form.Item
        name={at('strategy')}
        label={t('apiGov.pagination.strategy')}
        extra={strategy ? t(`apiGov.pagination.strategyHint_${strategy}`) : undefined}
        rules={optional ? undefined : [{ required: true, message: t('apiGov.pagination.required') }]}
      >
        <Select
          allowClear={optional}
          placeholder={optional ? t('apiGov.pagination.none') : t('apiGov.pagination.selectStrategy')}
          options={enumOptions(API_PAGINATION_STRATEGIES, apiPaginationStrategyLabel, t)}
        />
      </Form.Item>
      {strategy === 'CURSOR' && (
        <>
          <Form.Item
            name={at('cursor_path')}
            label={t('apiGov.pagination.cursorPath')}
            extra={t('apiGov.pagination.cursorPathHint')}
            rules={[required, dotPath]}
          >
            <Input maxLength={MAX_PAGINATION_TEXT} placeholder="meta.next_cursor" />
          </Form.Item>
          <Form.Item
            name={at('cursor_param')}
            label={t('apiGov.pagination.cursorParam')}
            extra={t('apiGov.pagination.cursorParamHint')}
            rules={[required]}
          >
            <Input maxLength={MAX_PAGINATION_TEXT} placeholder="cursor" />
          </Form.Item>
        </>
      )}
      {strategy === 'OFFSET' && (
        <>
          <Form.Item
            name={at('offset_param')}
            label={t('apiGov.pagination.offsetParam')}
            rules={[required]}
          >
            <Input maxLength={MAX_PAGINATION_TEXT} placeholder="offset" />
          </Form.Item>
          <Form.Item
            name={at('limit_param')}
            label={t('apiGov.pagination.limitParam')}
            dependencies={[at('offset_param')]}
            rules={[required, differsFromOffset]}
          >
            <Input maxLength={MAX_PAGINATION_TEXT} placeholder="limit" />
          </Form.Item>
          <Form.Item
            name={at('page_size')}
            label={t('apiGov.pagination.pageSize')}
            rules={[
              {
                required: true,
                type: 'number',
                min: 1,
                max: MAX_PAGINATION_PAGE_SIZE,
                message: t('apiGov.pagination.pageSizeRange', { max: MAX_PAGINATION_PAGE_SIZE }),
              },
            ]}
          >
            <InputNumber className="u-w-full" precision={0} placeholder="100" />
          </Form.Item>
        </>
      )}
      {strategy && (
        <>
          <Form.Item
            name={at('items_path')}
            label={t('apiGov.pagination.itemsPath')}
            extra={t(
              strategy === 'OFFSET'
                ? 'apiGov.pagination.itemsPathOffsetHint'
                : 'apiGov.pagination.itemsPathHint',
            )}
            rules={[dotPath]}
          >
            <Input maxLength={MAX_PAGINATION_TEXT} placeholder="data.items" />
          </Form.Item>
          <Form.Item
            name={at('max_pages')}
            label={t('apiGov.pagination.maxPages')}
            extra={t('apiGov.pagination.maxPagesHint')}
            rules={[{ type: 'number', min: 1, message: t('apiGov.pagination.maxPagesMin') }]}
          >
            <InputNumber className="u-w-full" precision={0} />
          </Form.Item>
        </>
      )}
    </>
  );
}
