import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import type { AuthUser } from '@/api/auth';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import type {
  ConfigurationCheckCode,
  ConfigurationCheckResult,
  ConfigurationCheckup,
  ConfigurationSeverity,
} from '@/types/api';

const { getConfigurationCheckup } = vi.hoisted(() => ({ getConfigurationCheckup: vi.fn() }));
vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return { ...actual, getConfigurationCheckup };
});

const { ConfigurationHealthWidget } = await import('./ConfigurationHealthWidget');

const check = (
  code: ConfigurationCheckCode,
  severity: ConfigurationSeverity,
  status: ConfigurationCheckResult['status'] = 'FAILED',
): ConfigurationCheckResult => ({
  code,
  area: 'SYSTEM',
  severity,
  status,
  finding_count: status === 'FAILED' ? 1 : 0,
  findings: [],
});

const checkup = (
  checks: ConfigurationCheckResult[],
  summary = { critical: 0, warning: 0, info: 0 },
): ConfigurationCheckup => ({ evaluated_at: '2026-12-29T09:14:00Z', summary, areas: [], checks });

function renderWidget(client = new QueryClient({ defaultOptions: { queries: { retry: false } } })) {
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <ConfigurationHealthWidget />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('ConfigurationHealthWidget (#1466)', () => {
  beforeEach(() => {
    useAuthStore.setState({
      user: { id: 'u', permissions: ['SETUP_PROGRESS_VIEW'] } as unknown as AuthUser,
    });
    getConfigurationCheckup.mockReset();
  });

  it('shows the counts and the three most severe problems, linking to the checkup', async () => {
    getConfigurationCheckup.mockResolvedValue(
      checkup(
        [
          check('UPDATE_AVAILABLE', 'INFO'),
          check('AI_CONFIG_UNUSABLE', 'WARNING'),
          check('AUDIT_SINK_FAILING', 'WARNING'),
          check('ENCRYPTION_KEY_DEMO', 'CRITICAL'),
        ],
        { critical: 1, warning: 2, info: 1 },
      ),
    );
    const { container } = renderWidget();
    expect(await screen.findByText('Critical: 1')).toBeInTheDocument();
    expect(screen.getByText('Warning: 2')).toBeInTheDocument();
    const problems = [...container.querySelectorAll('.af-activity-row a')];
    expect(problems.map((a) => a.textContent)).toEqual([
      'Demo encryption key in use',
      'AI configuration cannot be used',
      'Audit log export is failing',
    ]);
    for (const a of container.querySelectorAll('a')) {
      expect(a).toHaveAttribute('href', '/admin/checkup');
    }
  });

  it('says so when nothing is wrong', async () => {
    getConfigurationCheckup.mockResolvedValue(
      checkup([check('JWT_KEY_DEMO', 'CRITICAL', 'PASSED')]),
    );
    renderWidget();
    expect(await screen.findByText('No problems found')).toBeInTheDocument();
  });

  it('does not call a check that could not run a clean result', async () => {
    getConfigurationCheckup.mockResolvedValue(
      checkup([check('AUDIT_SINK_FAILING', 'WARNING', 'ERROR')]),
    );
    renderWidget();
    expect(await screen.findByText('Could not be checked')).toBeInTheDocument();
    expect(screen.getByText('Open the configuration checkup')).toHaveAttribute(
      'href',
      '/admin/checkup',
    );
    expect(screen.queryByText('No problems found')).toBeNull();
  });

  it('shows an error and retries', async () => {
    getConfigurationCheckup.mockRejectedValueOnce(new Error('boom'));
    getConfigurationCheckup.mockResolvedValue(checkup([]));
    renderWidget();
    fireEvent.click(await screen.findByText('Retry'));
    expect(await screen.findByText('No problems found')).toBeInTheDocument();
  });

  it('reuses a recent answer when the dashboard is opened again', async () => {
    getConfigurationCheckup.mockResolvedValue(checkup([]));
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const first = renderWidget(client);
    await screen.findByText('No problems found');
    first.unmount();
    renderWidget(client);
    await screen.findByText('No problems found');
    expect(getConfigurationCheckup).toHaveBeenCalledTimes(1);
  });
});
