import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import type { TFunction } from 'i18next';
import type { AuthUser } from '@/api/auth';
import { flattenNav, visibleNavGroups } from '@/components/common/navModel';
import { buildNavGroups } from '@/components/common/Sidebar';
import i18n from '@/i18n';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { useAuthStore } from '@/store/authStore';
import type { ConfigurationCheckup } from '@/types/api';
import type { Permission } from '@/utils/permissions';
import { NO_SWITCHED_OFF_WORK } from '@/hooks/useSwitchedOffSurfaceWork';

const { getConfigurationCheckup } = vi.hoisted(() => ({ getConfigurationCheckup: vi.fn() }));
vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return { ...actual, getConfigurationCheckup };
});

const { default: SettingsHubPage } = await import('../SettingsHubPage');

const checkup: ConfigurationCheckup = {
  evaluated_at: '2026-12-29T09:14:00Z',
  summary: { critical: 1, warning: 0, info: 0 },
  areas: [
    { area: 'DATASOURCES', configured: true },
    { area: 'REVIEW_PLANS', configured: true },
    { area: 'SAML', configured: false },
  ],
  checks: [
    {
      code: 'REVIEW_STAGE_APPROVER_SHORTFALL',
      area: 'REVIEW_PLANS',
      severity: 'CRITICAL',
      status: 'FAILED',
      finding_count: 1,
      findings: [{ subject_id: 'p1', subject_name: 'Production', args: {} }],
    },
  ],
};

function userWith(permissions: Permission[], over: Partial<AuthUser> = {}): AuthUser {
  return {
    id: 'u1',
    email: 'u@example.com',
    display_name: 'U',
    role: 'CUSTOM',
    role_id: null,
    permissions,
    auth_provider: 'LOCAL',
    totp_enabled: false,
    platform_admin: false,
    preferred_language: null,
    ...over,
  } as AuthUser;
}

function renderHub(user: AuthUser) {
  useAuthStore.setState({ user });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/admin']}>
        <SettingsHubPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const hrefs = (container: HTMLElement) =>
  [...container.querySelectorAll('.af-hub-card a')].map((a) => a.getAttribute('href'));

const card = (container: HTMLElement, href: string) =>
  container.querySelector(`.af-hub-card a[href="${href}"]`)!.closest('.af-hub-card') as HTMLElement;

const searchBox = () => screen.getByPlaceholderText('Search settings');

describe('SettingsHubPage (#1465)', () => {
  beforeEach(() => {
    getConfigurationCheckup.mockReset();
    getConfigurationCheckup.mockResolvedValue(checkup);
  });

  it.each([
    ['an admin', userWith(SYSTEM_ROLE_PERMISSIONS.ADMIN, { platform_admin: true })],
    ['an auditor', userWith(SYSTEM_ROLE_PERMISSIONS.AUDITOR)],
    ['a reviewer', userWith(SYSTEM_ROLE_PERMISSIONS.REVIEWER)],
  ])('shows %s exactly the destinations their sidebar offers', (_, user) => {
    const sidebar = visibleNavGroups(
      buildNavGroups(i18n.t.bind(i18n) as TFunction),
      user,
      NO_SWITCHED_OFF_WORK,
    );
    const expected = flattenNav(sidebar.filter((g) => !['general', 'workflow'].includes(g.id)));
    const { container } = renderHub(user);
    expect(expected.length).toBeGreaterThan(0);
    expect(hrefs(container)).toEqual(expected.map((e) => e.item.to));
  });

  it('shows one card, under its headings, to a user with one permission', () => {
    const { container } = renderHub(userWith(['REVIEW_PLAN_MANAGE']));
    expect(hrefs(container)).toEqual(['/admin/review-plans']);
    expect(container.querySelector('h2')).toHaveTextContent('Identity & access');
    expect(container.querySelector('h3')).toHaveTextContent('Access control');
    expect(card(container, '/admin/review-plans')).toHaveTextContent('Set who approves requests');
  });

  it('hides the sub-section of a governance domain that is switched off', () => {
    const permissions: Permission[] = ['DATASOURCE_MANAGE', 'API_CONNECTOR_MANAGE'];
    const on = renderHub(userWith(permissions));
    expect(hrefs(on.container)).toContain('/api-connectors');
    on.unmount();

    const off = renderHub(userWith(permissions, { governs_apis: false }));
    expect(hrefs(off.container)).not.toContain('/api-connectors');
    expect(hrefs(off.container)).toContain('/datasources');
  });

  it('sends no checkup request and shows no status without SETUP_PROGRESS_VIEW', () => {
    const { container } = renderHub(userWith(['DATASOURCE_MANAGE', 'REVIEW_PLAN_MANAGE']));
    expect(getConfigurationCheckup).not.toHaveBeenCalled();
    expect(container.querySelector('.af-hub-pill-loading')).toBeNull();
    expect(container).not.toHaveTextContent('Configured');
  });

  it('renders the cards at once and fills in the statuses when they arrive', async () => {
    const { container } = renderHub(userWith(SYSTEM_ROLE_PERMISSIONS.ADMIN));
    expect(hrefs(container)).toContain('/datasources');
    expect(card(container, '/datasources').querySelector('.af-hub-pill-loading')).not.toBeNull();
    expect(card(container, '/admin/users').querySelector('.af-hub-pill-loading')).toBeNull();

    await waitFor(() => expect(card(container, '/datasources')).toHaveTextContent('Configured'));
    expect(card(container, '/admin/review-plans')).toHaveTextContent('Needs attention');
    expect(card(container, '/admin/saml')).toHaveTextContent('Not configured');
    // Tabbing from card to card reads the status and the description, not only the title.
    expect(card(container, '/admin/review-plans').querySelector('a')).toHaveAccessibleDescription(
      /^Needs attention Set who approves requests/,
    );
    // Covered by the checkup, but nothing reported on it this time.
    expect(card(container, '/admin/scim')).not.toHaveTextContent(/configured|attention/i);
  });

  it('keeps the cards when the checkup fails, says so, and retries', async () => {
    getConfigurationCheckup.mockRejectedValueOnce(new Error('boom'));
    const { container } = renderHub(userWith(SYSTEM_ROLE_PERMISSIONS.ADMIN));
    await screen.findByText('Could not check which settings are configured');
    expect(hrefs(container)).toContain('/datasources');

    fireEvent.click(screen.getByText('Retry'));
    await waitFor(() => expect(card(container, '/datasources')).toHaveTextContent('Configured'));
    expect(screen.queryByText('Could not check which settings are configured')).toBeNull();
  });

  it('narrows the cards while typing, counts them, and says when nothing matches', () => {
    const { container } = renderHub(userWith(['AI_MANAGE', 'AUDIT_LOG_VIEW']));
    expect(screen.getByText('5 of 5')).toBeInTheDocument();

    fireEvent.change(searchBox(), { target: { value: 'langfuse' } });
    expect(hrefs(container)).toEqual(['/admin/langfuse']);
    expect(screen.getByText('1 of 5')).toBeInTheDocument();

    fireEvent.change(searchBox(), { target: { value: 'zzz' } });
    expect(hrefs(container)).toEqual([]);
    expect(screen.getByText('No settings match your search')).toBeInTheDocument();
  });

  it('explains an empty page to a user with nothing to configure', () => {
    const { container } = renderHub(userWith(SYSTEM_ROLE_PERMISSIONS.READONLY));
    expect(hrefs(container)).toEqual([]);
    expect(screen.getByText('Nothing to configure')).toBeInTheDocument();
    expect(screen.queryByPlaceholderText('Search settings')).toBeNull();
  });

  it('sums up the problems and links the checkup, and is silent when all is well', async () => {
    const strip = '.af-hub-checkup';
    const first = renderHub(userWith(SYSTEM_ROLE_PERMISSIONS.ADMIN));
    await waitFor(() => expect(first.container.querySelector(strip)).not.toBeNull());
    expect(first.container.querySelector(strip)).toHaveTextContent('Critical: 1');
    expect(first.container.querySelector(`${strip} a`)).toHaveAttribute('href', '/admin/checkup');
    first.unmount();

    getConfigurationCheckup.mockResolvedValue({
      ...checkup,
      summary: { critical: 0, warning: 0, info: 0 },
      checks: [],
    });
    const { container } = renderHub(userWith(SYSTEM_ROLE_PERMISSIONS.ADMIN));
    await waitFor(() => expect(card(container, '/datasources')).toHaveTextContent('Configured'));
    expect(container.querySelector(strip)).toBeNull();
  });
});
