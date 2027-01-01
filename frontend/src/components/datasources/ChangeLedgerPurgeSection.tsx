import { useRef, useState, type RefObject } from 'react';
import { App, Button, DatePicker, Form, Input, Select, Skeleton } from 'antd';
import { DeleteOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { LoadError } from '@/components/common/LoadError';
import { changeLedgerKeys, listRecordedValues, purgeRecordedValues } from '@/api/changeLedger';
import { apiErrorMessage } from '@/utils/apiErrors';
import { fmtDateOnly, fmtNum } from '@/utils/dateFormat';
import { isUuid } from '@/utils/listUrlParams';
import { showApiError } from '@/utils/showApiError';
import type {
  PurgeRecordedValuesInput,
  RecordedValuesFilter,
  RecordedValuesTable,
} from '@/types/api';

// Mirror the server's request constraints (PurgeRecordedValuesRequest).
const MAX_TABLES = 1000;
const MAX_REASON_LENGTH = 500;

const DATE_FORMAT = 'YYYY-MM-DD';
const DATE_FIELDS = ['from', 'to'] as const;

interface FormValues {
  tables?: string[];
  from?: Dayjs | null;
  to?: Dayjs | null;
  query_request_id?: string;
  reason: string;
}

/** The form's filters as the server reads them; whole days, in the browser's time zone. */
function toFilter({ from, to, query_request_id }: Partial<FormValues>): RecordedValuesFilter {
  return {
    from: from?.startOf('day').toISOString(),
    to: to?.endOf('day').toISOString(),
    query_request_id: query_request_id?.trim() || undefined,
  };
}

/** One missing end is fine: that side has no limit. */
function isOrdered(from?: Dayjs | null, to?: Dayjs | null) {
  return !from || !to || !to.isBefore(from, 'day');
}

/** How much of what was listed is in the chosen tables; no choice means all of them. */
function count(listed: RecordedValuesTable[], tables: string[] | undefined) {
  const chosen = listed.filter((row) => !tables?.length || tables.includes(row.table_name));
  return {
    entries: chosen.reduce((sum, row) => sum + row.entries, 0),
    rows: chosen.reduce((sum, row) => sum + row.rows, 0),
  };
}

/** Deletes recorded row values before their retention ends (#1680). */
export function ChangeLedgerPurgeSection({ dsId }: { dsId: string }) {
  const { t } = useTranslation();
  const sectionRef = useRef<HTMLElement>(null);
  const recordedQuery = useQuery({
    queryKey: changeLedgerKeys.recorded(dsId, {}),
    queryFn: () => listRecordedValues(dsId, {}),
    staleTime: 0,
  });

  return (
    <section
      ref={sectionRef}
      tabIndex={-1}
      // More than the save bar of the form above reaches down, or the bar covers the title.
      className="u-mt-10"
      aria-labelledby="change-ledger-purge-title"
    >
      <div className="u-mb-4">
        <div className="u-fw-600" id="change-ledger-purge-title">
          {t('datasources.settings.change_ledger.purge.title')}
        </div>
        <div className="muted u-text-xs u-max-w-text">
          {t('datasources.settings.change_ledger.purge.description')}
        </div>
      </div>
      {recordedQuery.isError && !recordedQuery.data ? (
        <LoadError
          title={t('datasources.settings.change_ledger.purge.load_error')}
          error={recordedQuery.error}
          onRetry={() => void recordedQuery.refetch()}
          retrying={recordedQuery.isFetching}
        />
      ) : !recordedQuery.data ? (
        <Skeleton active title={false} paragraph={{ rows: 2 }} />
      ) : recordedQuery.data.length === 0 ? (
        <div className="muted u-text-sm">
          {t('datasources.settings.change_ledger.purge.none')}
        </div>
      ) : (
        <PurgeForm key={dsId} dsId={dsId} sectionRef={sectionRef} />
      )}
    </section>
  );
}

function PurgeForm({
  dsId,
  sectionRef,
}: {
  dsId: string;
  sectionRef: RefObject<HTMLElement | null>;
}) {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const [form] = Form.useForm<FormValues>();
  const tables = Form.useWatch('tables', form);
  const from = Form.useWatch('from', form);
  const to = Form.useWatch('to', form);
  const queryId = Form.useWatch('query_request_id', form);

  const filter = toFilter({ from, to, query_request_id: queryId });
  const filterValid =
    isOrdered(from, to) && (!filter.query_request_id || isUuid(filter.query_request_id));
  const matchQuery = useQuery({
    queryKey: changeLedgerKeys.recorded(dsId, filter),
    queryFn: () => listRecordedValues(dsId, filter),
    enabled: filterValid,
    // Without a filter this is what the section has just loaded.
    staleTime: 10_000,
  });
  const listed = filterValid && !matchQuery.isError ? matchQuery.data : undefined;
  const match = listed && count(listed, tables);
  const matchText = ({ entries, rows }: { entries: number; rows: number }) =>
    t('datasources.settings.change_ledger.purge.match', {
      entries: fmtNum(entries),
      rows: fmtNum(rows),
    });

  const purgeMutation = useMutation({
    mutationFn: (input: PurgeRecordedValuesInput) => purgeRecordedValues(dsId, input),
    onSuccess: async (result) => {
      if (result.purged_entries === 0) {
        message.info(t('datasources.settings.change_ledger.purge.no_match'));
      } else {
        message.success(
          t('datasources.settings.change_ledger.purge.success', {
            entries: fmtNum(result.purged_entries),
            rows: fmtNum(result.purged_rows),
          }),
        );
      }
      // The query page keeps loaded values for an hour, and these no longer exist.
      queryClient.removeQueries({ queryKey: changeLedgerKeys.allChanges });
      await queryClient.invalidateQueries({ queryKey: changeLedgerKeys.recorded(dsId) });
      form.resetFields();
    },
    onError: (err) => {
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('datasources.settings.change_ledger.purge.error')),
      );
    },
  });

  const [counting, setCounting] = useState(false);
  const buttonRef = useRef<HTMLButtonElement>(null);

  const applyDate = (name: (typeof DATE_FIELDS)[number]) => (date: Dayjs | Dayjs[] | null) => {
    form.setFieldValue(name, Array.isArray(date) ? (date[0] ?? null) : date);
    // Shows or clears the message about the order; it has no other effect.
    form.validateFields(['to']).catch(() => undefined);
  };

  /** The date fields that show something else than the form holds, such as half a date. */
  const unappliedDates = (values: FormValues) =>
    DATE_FIELDS.filter((name) => {
      const picker = form.getFieldInstance(name) as { nativeElement?: HTMLElement } | undefined;
      const shown = picker?.nativeElement?.querySelector('input')?.value.trim();
      return shown !== (values[name]?.format(DATE_FORMAT) ?? '');
    });

  const onFinish = async (values: FormValues) => {
    const unapplied = unappliedDates(values);
    if (unapplied.length > 0) {
      form.setFields(
        unapplied.map((name) => ({
          name,
          errors: [t('datasources.settings.change_ledger.purge.date_incomplete')],
        })),
      );
      return;
    }
    const submitted = toFilter(values);
    const input: PurgeRecordedValuesInput = {
      ...submitted,
      tables: values.tables?.length ? values.tables : undefined,
      reason: values.reason.trim(),
    };
    // Counted again for exactly what is sent: the number on the page can be old, or belong to the
    // filter before the last change.
    let current: ReturnType<typeof count>;
    setCounting(true);
    try {
      current = count(
        await queryClient.query({
          queryKey: changeLedgerKeys.recorded(dsId, submitted),
          queryFn: () => listRecordedValues(dsId, submitted),
          staleTime: 0,
        }),
        input.tables,
      );
    } catch {
      // The form shows the error of this query, with a Retry button.
      return;
    } finally {
      setCounting(false);
    }
    // The person may have left the form while the count was running.
    if (!buttonRef.current) return;
    if (current.entries === 0) {
      message.info(t('datasources.settings.change_ledger.purge.no_match'));
      return;
    }
    let confirmed = false;
    modal.confirm({
      title: t('datasources.settings.change_ledger.purge.confirm_title'),
      content: (
        <>
          <p>
            {t('datasources.settings.change_ledger.purge.confirm_tables', {
              tables:
                input.tables?.join(', ') ??
                t('datasources.settings.change_ledger.purge.all_tables'),
            })}
          </p>
          <p>
            {input.from
              ? t('datasources.settings.change_ledger.purge.confirm_from', {
                  date: fmtDateOnly(input.from),
                })
              : t('datasources.settings.change_ledger.purge.confirm_from_any')}
          </p>
          <p>
            {input.to
              ? t('datasources.settings.change_ledger.purge.confirm_to', {
                  date: fmtDateOnly(input.to),
                })
              : t('datasources.settings.change_ledger.purge.confirm_to_any')}
          </p>
          {input.query_request_id && (
            <p>
              {t('datasources.settings.change_ledger.purge.confirm_query', {
                id: input.query_request_id,
              })}
            </p>
          )}
          <p>{matchText(current)}</p>
          <p>{t('datasources.settings.change_ledger.purge.confirm_body')}</p>
        </>
      ),
      okText: t('datasources.settings.change_ledger.purge.submit'),
      okButtonProps: { danger: true },
      // Enter, pressed once too often, must not delete.
      focusable: { autoFocusButton: 'cancel' },
      cancelText: t('common.cancel'),
      // onError has reported a failure; what was typed stays in the form.
      onOk: () => {
        // The button works again while the dialog fades out.
        if (confirmed) return undefined;
        confirmed = true;
        return purgeMutation.mutateAsync(input).catch(() => undefined);
      },
      // With nothing left to delete the form goes, and the button that had the focus with it.
      afterClose: () => {
        const left = queryClient.getQueryData<RecordedValuesTable[]>(
          changeLedgerKeys.recorded(dsId, {}),
        );
        if (!left?.length) sectionRef.current?.focus();
      },
    });
  };

  return (
    <Form<FormValues>
      form={form}
      // Not a <form>: Enter in a date field confirms the date, and must not ask about the purge too.
      component="div"
      name="change-ledger-purge"
      layout="vertical"
      onFinish={(values) => void onFinish(values)}
      className="u-max-w-text"
    >
      <Form.Item
        name="tables"
        label={t('datasources.settings.change_ledger.purge.label_tables')}
        extra={t('datasources.settings.change_ledger.purge.help_tables')}
        rules={[{ type: 'array', max: MAX_TABLES }]}
      >
        <Select
          mode="multiple"
          allowClear
          placeholder={t('datasources.settings.change_ledger.purge.all_tables')}
          options={listed?.map((row) => ({
            value: row.table_name,
            label: row.table_name,
            entries: row.entries,
            rows: row.rows,
          }))}
          optionRender={({ data }) => (
            <span className="u-flex u-justify-between u-gap-4">
              <code>{data.label}</code>
              <span className="muted u-text-xs">
                {t('datasources.settings.change_ledger.purge.option_count', {
                  entries: fmtNum(data.entries),
                  rows: fmtNum(data.rows),
                })}
              </span>
            </span>
          )}
        />
      </Form.Item>
      {/* Two fields, not a RangePicker, which shows a typed date without applying it while it waits
          for the other end. A DatePicker applies typed text only when it is left, and not always
          then, so each date goes into the form as it is typed (see also `unappliedDates`). */}
      <Form.Item extra={t('datasources.settings.change_ledger.purge.help_range')}>
        <div className="u-flex u-wrap u-gap-4">
          <Form.Item
            className="u-mb-2"
            name="from"
            label={t('datasources.settings.change_ledger.purge.label_from')}
          >
            <DatePicker format={DATE_FORMAT} onCalendarChange={applyDate('from')} />
          </Form.Item>
          <Form.Item
            className="u-mb-2"
            name="to"
            label={t('datasources.settings.change_ledger.purge.label_to')}
            dependencies={['from']}
            rules={[
              ({ getFieldValue }) => ({
                validator: (_rule, value?: Dayjs | null) =>
                  isOrdered(getFieldValue('from') as Dayjs | null | undefined, value)
                    ? Promise.resolve()
                    : Promise.reject(
                        new Error(t('datasources.settings.change_ledger.purge.range_invalid')),
                      ),
              }),
            ]}
          >
            <DatePicker format={DATE_FORMAT} onCalendarChange={applyDate('to')} />
          </Form.Item>
        </div>
      </Form.Item>
      <Form.Item
        name="query_request_id"
        label={t('datasources.settings.change_ledger.purge.label_query')}
        rules={[
          {
            validator: (_rule, value?: string) =>
              !value?.trim() || isUuid(value.trim())
                ? Promise.resolve()
                : Promise.reject(
                    new Error(t('datasources.settings.change_ledger.purge.query_invalid')),
                  ),
          },
        ]}
      >
        <Input className="mono" allowClear />
      </Form.Item>
      <Form.Item
        name="reason"
        label={t('datasources.settings.change_ledger.purge.label_reason')}
        extra={t('datasources.settings.change_ledger.purge.help_reason')}
        rules={[{ required: true, whitespace: true, max: MAX_REASON_LENGTH }]}
      >
        <Input.TextArea rows={2} maxLength={MAX_REASON_LENGTH} showCount />
      </Form.Item>
      {matchQuery.isError && (
        <div className="u-mb-4">
          <LoadError
            title={t('datasources.settings.change_ledger.purge.load_error')}
            error={matchQuery.error}
            onRetry={() => void matchQuery.refetch()}
            retrying={matchQuery.isFetching}
          />
        </div>
      )}
      <div role="status" className="u-text-sm u-mb-4">
        {match &&
          (match.entries > 0
            ? matchText(match)
            : t('datasources.settings.change_ledger.purge.no_match'))}
      </div>
      <Button
        ref={buttonRef}
        danger
        icon={<DeleteOutlined />}
        onClick={() => form.submit()}
        disabled={!match?.entries}
        loading={counting || purgeMutation.isPending}
      >
        {t('datasources.settings.change_ledger.purge.submit')}
      </Button>
    </Form>
  );
}
