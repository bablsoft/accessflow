import { Alert, Button, Form, Select, Switch } from 'antd';
import type { FormInstance } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Section } from '@/components/layout';
import { PermissionMatrix } from '@/components/datasources/access/PermissionMatrix';
import { useDatasourceGrants } from '@/components/datasources/access/useDatasourceGrants';
import { listReviewPlans, reviewPlanKeys } from '@/api/reviewPlans';
import { usePermission } from '@/utils/permissions';
import type { Datasource } from '@/types/api';

export interface AccessFormValues {
  review_plan_id: string | null;
  require_review_reads: boolean;
  require_review_writes: boolean;
}

interface AccessStepProps {
  form: FormInstance<AccessFormValues>;
  formId: string;
  createdDatasource: Datasource;
  onFinish: (values: AccessFormValues) => void;
  onValuesChange: () => void;
}

/** Who approves queries on the datasource the wizard just created, and who may send them. */
export function AccessStep({
  form,
  formId,
  createdDatasource,
  onFinish,
  onValuesChange,
}: AccessStepProps) {
  const { t } = useTranslation();
  const canGrant = usePermission('DATASOURCE_PERMISSION_MANAGE');
  const canManagePlans = usePermission('REVIEW_PLAN_MANAGE');
  // The "manage review plans" link opens another tab, so refresh the list on the way back.
  const reviewPlansQuery = useQuery({
    queryKey: reviewPlanKeys.lists(),
    queryFn: listReviewPlans,
    refetchOnWindowFocus: 'always',
  });

  return (
    <>
      <Form<AccessFormValues>
        id={formId}
        className="u-max-w-form"
        form={form}
        layout="vertical"
        requiredMark
        onFinish={onFinish}
        onValuesChange={onValuesChange}
        initialValues={{
          review_plan_id: createdDatasource.review_plan_id ?? null,
          require_review_reads: createdDatasource.require_review_reads,
          require_review_writes: createdDatasource.require_review_writes,
        }}
      >
        <Section
          title={t('datasources.create.section_review')}
          description={t('datasources.create.section_review_help')}
        >
          <Form.Item
            label={t('datasources.create.label_review_plan')}
            name="review_plan_id"
            extra={
              <>
                {t('datasources.create.review_plan_help')}
                {canManagePlans && (
                  <>
                    {' '}
                    <a href="/admin/review-plans" target="_blank" rel="noopener noreferrer">
                      {t('datasources.create.manage_review_plans_link')}
                    </a>
                  </>
                )}
              </>
            }
          >
            <Select
              allowClear
              loading={reviewPlansQuery.isLoading}
              placeholder={
                reviewPlansQuery.isLoading
                  ? t('datasources.create.review_plan_loading')
                  : t('datasources.create.review_plan_placeholder')
              }
              options={(reviewPlansQuery.data ?? []).map((plan) => ({
                value: plan.id,
                label: plan.name,
              }))}
            />
          </Form.Item>
          {reviewPlansQuery.isError && (
            <LoadError
              title={t('admin.review_plans.load_error')}
              onRetry={() => void reviewPlansQuery.refetch()}
            />
          )}
          <Form.Item noStyle dependencies={['review_plan_id']}>
            {({ getFieldValue }) =>
              getFieldValue('review_plan_id') ? null : (
                <Alert
                  type="warning"
                  showIcon
                  className="u-mb-4"
                  title={t('datasources.create.access_no_plan_warning')}
                />
              )
            }
          </Form.Item>
          <div className="af-wizard-fields">
            <Form.Item
              label={t('datasources.create.label_require_writes')}
              name="require_review_writes"
              extra={t('datasources.create.require_writes_help')}
              valuePropName="checked"
            >
              <Switch />
            </Form.Item>
            <Form.Item
              label={t('datasources.create.label_require_reads')}
              name="require_review_reads"
              extra={t('datasources.create.require_reads_help')}
              valuePropName="checked"
            >
              <Switch />
            </Form.Item>
          </div>
        </Section>
      </Form>
      {/* Outside the form: grants are saved one by one, not with the step. */}
      <Section
        title={t('datasources.create.section_access')}
        description={canGrant ? t('datasources.create.access_saved_immediately') : undefined}
      >
        {canGrant ? (
          <Grants datasource={createdDatasource} />
        ) : (
          <Alert type="info" showIcon title={t('datasources.create.access_no_permission')} />
        )}
      </Section>
    </>
  );
}

function Grants({ datasource }: { datasource: Datasource }) {
  const { t } = useTranslation();
  const { users, groups } = useDatasourceGrants(datasource.id);
  const nobodyGranted = users.data?.length === 0 && groups.data?.length === 0;

  return (
    <>
      {(users.isError || groups.isError) && (
        <LoadError
          title={t('datasources.create.access_load_error')}
          onRetry={() => {
            if (users.isError) void users.refetch();
            if (groups.isError) void groups.refetch();
          }}
        />
      )}
      {nobodyGranted && (
        <Alert
          type="warning"
          showIcon
          className="u-mb-4"
          title={t('datasources.create.access_nobody_warning')}
        />
      )}
      <PermissionMatrix
        dsId={datasource.id}
        dbType={datasource.db_type}
        maxRowsPerQuery={datasource.max_rows_per_query}
      />
    </>
  );
}

function LoadError({ title, onRetry }: { title: string; onRetry: () => void }) {
  const { t } = useTranslation();
  return (
    <Alert
      type="error"
      showIcon
      className="u-mb-4"
      title={title}
      action={
        <Button size="small" onClick={onRetry}>
          {t('common.retry')}
        </Button>
      }
    />
  );
}
