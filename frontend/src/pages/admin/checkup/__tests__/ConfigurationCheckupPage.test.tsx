import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import type { AuthUser } from '@/api/auth';
import '@/i18n';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';
import type { ConfigurationCheckResult, ConfigurationCheckup } from '@/types/api';
import type { Permission } from '@/utils/permissions';

const { getConfigurationCheckup } = vi.hoisted(() => ({ getConfigurationCheckup: vi.fn() }));
vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return { ...actual, getConfigurationCheckup };
});

const { default: ConfigurationCheckupPage } = await import('../ConfigurationCheckupPage');

const failed = (
  over: Pick<ConfigurationCheckResult, 'code' | 'area' | 'severity' | 'findings'> &
    Partial<ConfigurationCheckResult>,
): ConfigurationCheckResult => ({
  status: 'FAILED',
  finding_count: over.findings.length,
  ...over,
});

const passed: ConfigurationCheckResult = {
  code: 'JWT_KEY_DEMO',
  area: 'SYSTEM',
  severity: 'CRITICAL',
  status: 'PASSED',
  finding_count: 0,
  findings: [],
};
const errored: ConfigurationCheckResult = {
  ...passed,
  code: 'AUDIT_SINK_FAILING',
  area: 'AUDIT_SINKS',
  severity: 'WARNING',
  status: 'ERROR',
};

const report: ConfigurationCheckup = {
  evaluated_at: '2026-12-29T09:14:00Z',
  summary: { critical: 1, warning: 31, info: 1 },
  areas: [],
  checks: [
    failed({
      code: 'UPDATE_AVAILABLE',
      area: 'SYSTEM',
      severity: 'INFO',
      findings: [{ args: { current_version: '1.0.0', latest_version: '1.1.0' } }],
    }),
    failed({
      code: 'DATASOURCE_NO_REVIEW_PLAN',
      area: 'DATASOURCES',
      severity: 'WARNING',
      finding_count: 30,
      findings: [
        { subject_id: 'ds-1', subject_name: 'Orders', args: {} },
        { subject_id: 'ds-2', subject_name: 'Payroll', args: {} },
      ],
    }),
    failed({
      code: 'SAML_IDP_CERTIFICATE_EXPIRED',
      area: 'SAML',
      severity: 'WARNING',
      findings: [{ args: {} }],
    }),
    failed({
      code: 'ENCRYPTION_KEY_DEMO',
      area: 'SYSTEM',
      severity: 'CRITICAL',
      findings: [{ args: {} }],
    }),
    passed,
    errored,
  ],
};
const clear: ConfigurationCheckup = {
  ...report,
  summary: { critical: 0, warning: 0, info: 0 },
  checks: [passed],
};

function renderPage(permissions: Permission[] = SYSTEM_ROLE_PERMISSIONS.ADMIN) {
  useAuthStore.setState({ user: { id: 'u', role: 'CUSTOM', permissions } as unknown as AuthUser });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/admin/checkup']}>
        <ConfigurationCheckupPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const card = (code: string) => screen.findByTestId(`checkup-${code}`);
const hrefs = (el: HTMLElement) =>
  [...el.querySelectorAll('a')].map((a) => a.getAttribute('href'));

describe('ConfigurationCheckupPage (#1466)', () => {
  beforeEach(() => {
    getConfigurationCheckup.mockReset();
    getConfigurationCheckup.mockResolvedValue(report);
  });

  it('lists the problems, most severe first, with what they mean', async () => {
    const { container } = renderPage();
    const demoKey = await card('ENCRYPTION_KEY_DEMO');
    expect(
      [...container.querySelectorAll('[data-testid^="checkup-"]')].map((e) =>
        e.getAttribute('data-testid'),
      ),
    ).toEqual([
      'checkup-ENCRYPTION_KEY_DEMO',
      'checkup-DATASOURCE_NO_REVIEW_PLAN',
      'checkup-SAML_IDP_CERTIFICATE_EXPIRED',
      'checkup-UPDATE_AVAILABLE',
    ]);
    expect(demoKey).toHaveTextContent('Demo encryption key in use');
    expect(demoKey).toHaveTextContent('Critical');
    expect(demoKey).toHaveTextContent('Set your own ENCRYPTION_KEY');
    // An environment variable, so there is no page to open and no finding worth a row.
    expect(hrefs(demoKey)).toEqual([]);
    expect(demoKey.querySelector('ul')).toBeNull();
  });

  it('announces the counts, including the check that could not run', async () => {
    const { container } = renderPage();
    await card('ENCRYPTION_KEY_DEMO');
    const status = container.querySelector('[role="status"]');
    expect(status).toHaveTextContent('Critical: 1');
    expect(status).toHaveTextContent('Warning: 31');
    expect(status).toHaveTextContent('Info: 1');
    expect(status).toHaveTextContent('Could not be checked: 1');
    expect(status).toHaveTextContent('Checked on');
  });

  it('links each datasource to its own settings and counts the ones not listed', async () => {
    renderPage();
    const datasources = await card('DATASOURCE_NO_REVIEW_PLAN');
    expect(hrefs(datasources)).toEqual([
      '/datasources/ds-1/settings',
      '/datasources/ds-2/settings',
    ]);
    expect(
      within(datasources).getByLabelText('Open datasource settings: Payroll'),
    ).toBeInTheDocument();
    expect(datasources).toHaveTextContent('Not listed here: 28 more');
  });

  it('links the page that fixes a check, and the release notes in a new tab', async () => {
    renderPage();
    const saml = await card('SAML_IDP_CERTIFICATE_EXPIRED');
    expect(saml).toHaveTextContent('The certificate cannot be read.');
    expect(within(saml).getByText('Open SAML / SSO')).toHaveAttribute('href', '/admin/saml');

    const notes = (await card('UPDATE_AVAILABLE')).querySelector('a')!;
    expect(notes).toHaveAttribute('href', expect.stringMatching(/^https:/));
    expect(notes).toHaveAttribute('target', '_blank');
    expect(notes).toHaveAttribute('rel', 'noopener noreferrer');
    expect(notes).toHaveAttribute('aria-label', 'Release notes (opens in a new tab)');
  });

  it('explains a problem but links no page the reader may not open', async () => {
    renderPage(['SETUP_PROGRESS_VIEW', 'DATASOURCE_MANAGE']);
    const saml = await card('SAML_IDP_CERTIFICATE_EXPIRED');
    expect(saml).toHaveTextContent('Identity provider certificate expired');
    expect(hrefs(saml)).toEqual([]);
    expect(hrefs(await card('DATASOURCE_NO_REVIEW_PLAN'))).toHaveLength(2);
  });

  it('keeps a check that could not run apart from the problems and the passed checks', async () => {
    renderPage();
    const heading = await screen.findByText('Could not be checked', { selector: 'h2' });
    const section = heading.closest('section')!;
    expect(section).toHaveTextContent('Audit log export is failing');
    expect(section).toHaveTextContent('does not know whether there are any');
    expect(section).not.toHaveTextContent('Demo sign-in key in use');
  });

  it('folds the passed checks away', async () => {
    renderPage();
    const toggle = (await screen.findByText('Passed checks (1)')).closest('button')!;
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(await screen.findByText('Demo sign-in key in use')).toBeInTheDocument();
  });

  it('says all is well only when every check ran', async () => {
    getConfigurationCheckup.mockResolvedValue(clear);
    const first = renderPage();
    await screen.findByText('No problems found');
    expect(screen.queryByText('Problems found')).toBeNull();
    first.unmount();

    getConfigurationCheckup.mockResolvedValue({ ...clear, checks: [passed, errored] });
    renderPage();
    await screen.findByText('Audit log export is failing');
    expect(screen.queryByText('No problems found')).toBeNull();
  });

  it('runs the checks again on request', async () => {
    renderPage();
    await card('ENCRYPTION_KEY_DEMO');
    getConfigurationCheckup.mockResolvedValue(clear);
    fireEvent.click(screen.getByText('Run again'));
    await screen.findByText('No problems found');
    expect(getConfigurationCheckup).toHaveBeenCalledTimes(2);
  });

  it('announces a clean result, and a result that did not change', async () => {
    const { container } = renderPage();
    const region = container.querySelector('[role="status"]');
    expect(region).toBeEmptyDOMElement();
    await card('ENCRYPTION_KEY_DEMO');

    const before = region?.firstElementChild;
    fireEvent.click(screen.getByText('Run again'));
    await waitFor(() => expect(region?.firstElementChild).not.toBe(before));
    expect(region).toHaveTextContent('Critical: 1');

    getConfigurationCheckup.mockResolvedValue(clear);
    fireEvent.click(screen.getByText('Run again'));
    await waitFor(() => expect(region).toHaveTextContent('No problems found'));
  });

  it('shows a problem whose severity it does not know instead of an all-clear', async () => {
    const severity = 'BLOCKER' as ConfigurationCheckResult['severity'];
    getConfigurationCheckup.mockResolvedValue({
      ...clear,
      checks: [
        failed({ code: 'AI_CONFIG_UNUSABLE', area: 'AI_CONFIGS', severity, findings: [{ args: {} }] }),
      ],
    });
    renderPage();
    expect(await card('AI_CONFIG_UNUSABLE')).toHaveTextContent('BLOCKER');
    expect(screen.queryByText('No problems found')).toBeNull();
  });

  it('keeps the last result under the error of a failed run, and retries', async () => {
    renderPage();
    await card('ENCRYPTION_KEY_DEMO');
    getConfigurationCheckup.mockRejectedValueOnce(new Error('boom'));
    fireEvent.click(screen.getByText('Run again'));
    await screen.findByText('The configuration could not be checked');
    expect(await card('ENCRYPTION_KEY_DEMO')).toBeInTheDocument();

    fireEvent.click(screen.getByText('Retry'));
    await waitFor(() =>
      expect(screen.queryByText('The configuration could not be checked')).toBeNull(),
    );
  });
});
