import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntdApp, Form } from 'antd';
import { QueryClient, QueryClientProvider, focusManager } from '@tanstack/react-query';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type { Datasource } from '@/types/api';

const listPermissions = vi.fn();
const listGroupPermissions = vi.fn();
const listReviewPlans = vi.fn();

vi.mock('@/api/datasources', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/datasources')>()),
  listPermissions: (...args: unknown[]) => listPermissions(...args),
  listGroupPermissions: (...args: unknown[]) => listGroupPermissions(...args),
  getDatasourceSchema: () => Promise.resolve({ schemas: [] }),
}));
vi.mock('@/api/reviewPlans', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/reviewPlans')>()),
  listReviewPlans: () => listReviewPlans(),
}));
vi.mock('@/api/groups', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/groups')>()),
  listAllGroups: () => Promise.resolve([]),
}));
vi.mock('@/api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/admin')>()),
  listUsers: () =>
    Promise.resolve({ content: [], page: 0, size: 100, total_elements: 0, total_pages: 0 }),
}));

const { AccessStep } = await import('../AccessStep');
type AccessFormValues = import('../AccessStep').AccessFormValues;

const datasource = {
  id: 'ds-1',
  db_type: 'POSTGRESQL',
  max_rows_per_query: 1000,
  require_review_reads: false,
  require_review_writes: true,
  review_plan_id: null,
} as Datasource;

const NO_PLAN = /No review plan selected/;
const NOBODY = /Nobody has been granted access yet/;
const onFinish = vi.fn();

function Harness({ value }: { value: Datasource }) {
  const [form] = Form.useForm<AccessFormValues>();
  return (
    <AccessStep
      form={form}
      formId="access"
      createdDatasource={value}
      onFinish={onFinish}
      onValuesChange={() => {}}
    />
  );
}

function renderStep(value: Datasource = datasource) {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <AntdApp>
        <Harness value={value} />
      </AntdApp>
    </QueryClientProvider>,
  );
}

function signInWith(...permissions: string[]) {
  useAuthStore.setState({
    user: {
      id: 'admin-1',
      email: 'admin@example.com',
      display_name: 'Admin',
      role: 'ADMIN',
      role_id: null,
      permissions,
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: null,
    },
    accessToken: 'token',
  });
}

describe('AccessStep', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    listPermissions.mockResolvedValue([]);
    listGroupPermissions.mockResolvedValue([]);
    listReviewPlans.mockResolvedValue([{ id: 'plan-1', name: 'Two approvers' }]);
    signInWith('DATASOURCE_MANAGE', 'DATASOURCE_PERMISSION_MANAGE', 'REVIEW_PLAN_MANAGE');
  });

  it('warns about a missing review plan until one is picked', async () => {
    renderStep();
    expect(screen.getByText(NO_PLAN)).toBeInTheDocument();

    fireEvent.mouseDown(screen.getByLabelText('Review plan'));
    fireEvent.click(await screen.findByText('Two approvers'));
    await waitFor(() => expect(screen.queryByText(NO_PLAN)).toBeNull());
  });

  it('starts from the review policy the datasource already has', async () => {
    renderStep({ ...datasource, review_plan_id: 'plan-1', require_review_reads: true });
    expect(await screen.findByText('Two approvers')).toBeInTheDocument();
    expect(screen.queryByText(NO_PLAN)).toBeNull();
    expect(screen.getByLabelText('Require review for reads')).toBeChecked();
  });

  it('reads the plans again when the admin comes back from another tab', async () => {
    renderStep();
    await waitFor(() => expect(listReviewPlans).toHaveBeenCalledTimes(1));
    focusManager.setFocused(false);
    focusManager.setFocused(true);
    await waitFor(() => expect(listReviewPlans).toHaveBeenCalledTimes(2));
    focusManager.setFocused(undefined);
  });

  it('links to the review plans only for someone who can manage them', () => {
    renderStep();
    const link = screen.getByText('Manage review plans');
    expect(link).toHaveAttribute('href', '/admin/review-plans');
    expect(link).toHaveAttribute('target', '_blank');
  });

  it('hides that link without the permission', () => {
    signInWith('DATASOURCE_MANAGE', 'DATASOURCE_PERMISSION_MANAGE');
    renderStep();
    expect(screen.queryByText('Manage review plans')).toBeNull();
  });

  it('says nobody can use the datasource once both lists are known to be empty', async () => {
    let answerGroups: (value: unknown[]) => void = () => {};
    listGroupPermissions.mockReturnValue(
      new Promise((resolve) => {
        answerGroups = resolve;
      }),
    );
    renderStep();
    await waitFor(() => expect(listPermissions).toHaveBeenCalled());
    expect(screen.queryByText(NOBODY)).toBeNull();

    answerGroups([]);
    expect(await screen.findByText(NOBODY)).toBeInTheDocument();
    // The matrix shares the two queries, so each list is asked for once.
    expect(listPermissions).toHaveBeenCalledTimes(1);
  });

  it('stays quiet when a group has access', async () => {
    listGroupPermissions.mockResolvedValue([{ id: 'gp-1', group_id: 'g-1', group_name: 'Analysts' }]);
    renderStep();
    await screen.findByText('Analysts');
    expect(screen.queryByText(NOBODY)).toBeNull();
  });

  it('says a grant list failed to load, instead of calling it empty, and retries it', async () => {
    listPermissions.mockRejectedValueOnce(new Error('boom'));
    renderStep();
    const error = await screen.findByText('Could not load who has access.');
    expect(screen.queryByText(NOBODY)).toBeNull();

    fireEvent.click(within(error.closest<HTMLElement>('.ant-alert')!).getByText('Retry'));
    expect(await screen.findByText(NOBODY)).toBeInTheDocument();
    expect(screen.queryByText('Could not load who has access.')).toBeNull();
    expect(listGroupPermissions).toHaveBeenCalledTimes(1);
  });

  it('says the review plans failed to load and retries them', async () => {
    listReviewPlans.mockRejectedValueOnce(new Error('boom'));
    renderStep();
    const error = await screen.findByText('Failed to load review plans');
    fireEvent.click(within(error.closest<HTMLElement>('.ant-alert')!).getByText('Retry'));
    await waitFor(() => expect(screen.queryByText('Failed to load review plans')).toBeNull());
    expect(listReviewPlans).toHaveBeenCalledTimes(2);
  });

  it('asks for no grants and names the Permissions tab without the grant permission', () => {
    signInWith('DATASOURCE_MANAGE');
    renderStep();
    expect(screen.getByText(/You do not have permission to grant access/)).toHaveTextContent(
      'Permissions tab',
    );
    expect(screen.queryByText('Grant access')).toBeNull();
    expect(listPermissions).not.toHaveBeenCalled();
    expect(listGroupPermissions).not.toHaveBeenCalled();
  });

  it('does not submit the step when the grant form is submitted', async () => {
    renderStep();
    fireEvent.click(await screen.findByText('Grant access'));
    const dialog = await screen.findByRole('dialog');
    fireEvent.submit(dialog.querySelector('form')!);
    expect(await within(dialog).findByText('Pick a user to grant access to.')).toBeInTheDocument();
    expect(onFinish).not.toHaveBeenCalled();
  });
});
