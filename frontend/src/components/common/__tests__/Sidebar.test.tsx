import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import type { TFunction } from 'i18next';
import { Sidebar, buildNavGroups } from '../Sidebar';
import { flattenNav, visibleNavGroups } from '../navModel';
import type { Permission } from '@/utils/permissions';
import type { AuthUser } from '@/api/auth';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { usePreferencesStore } from '@/store/preferencesStore';
import { NO_SWITCHED_OFF_WORK } from '@/hooks/useSwitchedOffSurfaceWork';

// The brand's VersionBadge queries the update endpoint; keep it silent so the nav assertions
// below never depend on the network or on a resolved snapshot.
vi.mock('@/api/updates', () => ({
  fetchUpdateStatus: vi.fn().mockResolvedValue({
    current_version: '1.0.0-SNAPSHOT',
    latest_version: null,
    update_available: false,
    changelog_url: null,
    checked_at: null,
    status: 'UNKNOWN',
  }),
  updateKeys: { all: ['updates'], status: () => ['updates', 'status'] },
}));

// Switched-off self-service surfaces probe their queues and the user's own erasure requests; keep
// those probes off the network and empty unless a test says otherwise.
const switchedOff = vi.hoisted(() => ({
  accessQueue: vi.fn(),
  erasureQueue: vi.fn(),
  myErasures: vi.fn(),
}));
const emptyPage = { content: [], page: 0, size: 1, total_elements: 0, total_pages: 0 };
vi.mock('@/api/accessRequests', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/accessRequests')>()),
  listPendingAccessRequests: switchedOff.accessQueue,
}));
vi.mock('@/api/lifecycle', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/lifecycle')>()),
  listErasureQueue: switchedOff.erasureQueue,
  listMyErasures: switchedOff.myErasures,
}));

function renderSidebar(user: AuthUser, collapsed = false, route = '/dashboard') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[route]}>
        <Sidebar
          user={user}
          pendingCount={0}
          collapsed={collapsed}
          onToggle={() => undefined}
          mobileOpen={false}
          onMobileClose={() => undefined}
        />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

/** The `<div>` holding one sub-section's links, addressed the way `aria-controls` does. */
function subgroupItems(container: HTMLElement, id: string): HTMLElement | null {
  return container.querySelector(`#af-nav-sub-${id}`);
}

/**
 * One top-level group by its heading. Sub-section labels repeat across groups ("Database" sits
 * under both Workflow and Connections), so every sub-section assertion is scoped through this.
 */
function group(label: string): HTMLElement {
  return screen.getByRole('group', { name: label });
}

/** The subset of `screen` / `within(…)` the `link` helper needs — both satisfy it structurally. */
interface RoleQueries {
  getByRole: (role: string, options: { name: RegExp }) => HTMLElement;
}

/**
 * AntD prefixes every link's accessible name with its icon's `aria-label` ("home Dashboard"),
 * so nav links are matched on a substring rather than exactly.
 */
function link(scope: RoleQueries, label: string): HTMLElement {
  return scope.getByRole('link', { name: new RegExp(label) });
}

const adminUser: AuthUser = {
  id: 'u1',
  email: 'admin@example.com',
  display_name: 'Ada Admin',
  role: 'ADMIN',
  role_id: null,
  permissions: SYSTEM_ROLE_PERMISSIONS.ADMIN,
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
};

const readonlyUser: AuthUser = {
  id: 'u2',
  email: 'readonly@example.com',
  display_name: 'Read Only',
  role: 'READONLY',
  role_id: null,
  permissions: SYSTEM_ROLE_PERMISSIONS.READONLY,
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
};

/**
 * Every sub-section id the nav declares. Sub-sections start collapsed, so a test whose subject is
 * the items inside one seeds the whole set expanded rather than repeating a header click.
 */
const ALL_SUBGROUPS = [
  'workflow-database',
  'workflow-api',
  'workflow-deployments',
  'workflow-request-groups',
  'workflow-schema-changes',
  'workflow-access-lifecycle',
  'connections-database',
  'connections-api',
  'connections-deployments',
  'security-identity',
  'security-access-control',
  'security-data-governance',
  'security-audit-compliance',
  'system-ai',
];

function expandAll() {
  usePreferencesStore.setState({ navExpandedSubgroups: [...ALL_SUBGROUPS] });
}

beforeEach(() => {
  usePreferencesStore.setState({ navExpandedSubgroups: [] });
});

beforeEach(() => {
  switchedOff.accessQueue.mockReset().mockResolvedValue(emptyPage);
  switchedOff.erasureQueue.mockReset().mockResolvedValue(emptyPage);
  switchedOff.myErasures.mockReset().mockResolvedValue(emptyPage);
});

describe('Sidebar', () => {
  it('shows the platform group with Scheduled jobs only to a platform admin', () => {
    const { unmount } = renderSidebar(adminUser);
    expect(screen.queryByText('Scheduled jobs')).not.toBeInTheDocument();
    unmount();

    renderSidebar({ ...adminUser, platform_admin: true });
    expect(link(within(group('Platform')), 'Scheduled jobs')).toHaveAttribute('href', '/admin/jobs');
  });

  it('shows every group heading for an admin', () => {
    renderSidebar(adminUser);
    expect(screen.getByText('Workflow')).toBeInTheDocument();
    expect(screen.getByText('Connections')).toBeInTheDocument();
    expect(screen.getByText('Identity & access')).toBeInTheDocument();
    expect(screen.getByText('Governance & audit')).toBeInTheDocument();
    expect(screen.getByText('System')).toBeInTheDocument();
  });

  it('renders admin-only items for an admin user', () => {
    expandAll();
    renderSidebar(adminUser);
    expect(screen.getByText('Users')).toBeInTheDocument();
    expect(screen.getByText('Audit log')).toBeInTheDocument();
    expect(screen.getByText('Datasources')).toBeInTheDocument();
    expect(screen.getByText('AI configurations')).toBeInTheDocument();
  });

  describe('settings link (#1465)', () => {
    const settings = (container: HTMLElement) =>
      container.querySelector<HTMLAnchorElement>('a[href="/admin"]');

    it('sits above the first group the hub covers and cannot be pinned', () => {
      const { container } = renderSidebar(adminUser);
      const row = settings(container)?.closest('.af-sidebar-settings');
      expect(row).toHaveTextContent('Settings');
      expect(row?.nextElementSibling).toBe(group('Connections'));
      expect(row?.querySelector('button')).toBeNull();
    });

    it('is hidden when the hub would be empty', () => {
      const { container } = renderSidebar(readonlyUser);
      expect(settings(container)).toBeNull();
    });

    it('is shown to a user with a single configuration page', () => {
      const { container } = renderSidebar({ ...readonlyUser, permissions: ['AUDIT_LOG_VIEW'] });
      expect(settings(container)).not.toBeNull();
    });

    it('is active on the hub only, not on the pages below it', () => {
      const { container, unmount } = renderSidebar(adminUser, false, '/admin');
      expect(settings(container)).toHaveClass('active');
      expect(container.querySelectorAll('a.active')).toHaveLength(1);
      unmount();

      expandAll();
      const below = renderSidebar(adminUser, false, '/admin/users');
      expect(settings(below.container)).not.toHaveClass('active');
      // Assistive tech is told the same: one current page, and it is not the hub.
      const current = [...below.container.querySelectorAll('a[aria-current="page"]')];
      expect(current.map((a) => a.getAttribute('href'))).toEqual(['/admin/users']);
    });

    it('stays reachable by name on the icon rail', () => {
      const { container } = renderSidebar(adminUser, true);
      expect(settings(container)).toHaveAttribute('aria-label', 'Settings');
    });
  });

  it('hides admin groups for a READONLY user', () => {
    renderSidebar(readonlyUser);
    expect(screen.queryByRole('group', { name: 'Connections' })).not.toBeInTheDocument();
    expect(screen.queryByText('Identity & access')).not.toBeInTheDocument();
    expect(screen.queryByText('System')).not.toBeInTheDocument();
    expect(screen.queryByText('Users')).not.toBeInTheDocument();
    expect(screen.queryByText('Audit log')).not.toBeInTheDocument();
  });

  it('shows the Query history item to a READONLY user (only-visible workflow item)', () => {
    expandAll();
    renderSidebar(readonlyUser);
    expect(screen.getByText('Query history')).toBeInTheDocument();
    expect(screen.queryByText('Query editor')).not.toBeInTheDocument();
    expect(screen.queryByText('Review queue')).not.toBeInTheDocument();
  });

  it('renders the translated role label in the footer instead of the raw enum value', () => {
    const { container } = renderSidebar(adminUser);
    const footer = container.querySelector('.af-sidebar-footer') as HTMLElement;
    const roleEl = within(footer).getByText('Admin');
    expect(roleEl).toBeInTheDocument();
    expect(roleEl.className).toContain('mono');
    expect(within(footer).queryByText('ADMIN')).not.toBeInTheDocument();
  });
});

describe('Sidebar — top generic group (AF-837)', () => {
  it('puts Dashboard, My requests and Review queue in an unlabelled group above Workflow', () => {
    const { container } = renderSidebar(adminUser);
    const first = container.querySelectorAll('.af-sidebar-group')[0] as HTMLElement;
    expect([...first.querySelectorAll('a')].map((a) => a.getAttribute('href'))).toEqual([
      '/dashboard',
      '/my-requests',
      '/reviews',
    ]);
    // No divider heading, and no sub-sections — the generic entries stay ungrouped.
    expect(first.querySelector('.af-sidebar-divider')).toBeNull();
    expect(first.querySelector('.af-sidebar-subgroup')).toBeNull();
    expect(first.getAttribute('role')).toBeNull();
  });
});

describe('Sidebar — sub-sections (AF-837)', () => {
  it('renders sub-section headers as collapsed disclosure buttons by default', () => {
    // A first login shows every sub-section closed — the user opens the ones they need.
    const { container } = renderSidebar(adminUser);
    const header = within(group('Identity & access'))
      .getByRole('button', { name: 'Expand Identity section' });
    expect(header).toHaveAttribute('aria-expanded', 'false');
    expect(header).toHaveAttribute('aria-controls', 'af-nav-sub-security-identity');
    expect(subgroupItems(container, 'security-identity')!).toBeEmptyDOMElement();
    expect(screen.queryByRole('link', { name: /Users/ })).not.toBeInTheDocument();
  });

  it('opens no sub-section on a route that belongs to none', () => {
    const { container } = renderSidebar(adminUser, false, '/dashboard');
    expect(container.querySelectorAll('button[aria-expanded="true"]').length).toBe(0);
  });

  it('groups the workflow entries by domain', () => {
    expandAll();
    const { container } = renderSidebar(adminUser);
    const deployments = within(subgroupItems(container, 'workflow-deployments')!);
    expect(link(deployments, 'Deployments')).toBeInTheDocument();
    expect(link(deployments, 'Version Matrix')).toBeInTheDocument();
    // Since #772 deployment reviews live in the unified Review queue, not under Deployments.
    expect(deployments.queryByRole('link', { name: /Review/ })).not.toBeInTheDocument();

    const database = within(subgroupItems(container, 'workflow-database')!);
    expect(link(database, 'Query editor')).toBeInTheDocument();
    expect(link(database, 'Query history')).toBeInTheDocument();
  });

  it("renders a group's own items above its sub-sections", () => {
    renderSidebar(adminUser);
    const children = Array.from(group('System').children);
    const languages = children.findIndex((c) => c.textContent === 'Languages');
    const aiSection = children.findIndex((c) => c.classList.contains('af-sidebar-subgroup'));
    expect(languages).toBeGreaterThan(-1);
    expect(aiSection).toBeGreaterThan(languages);
  });

  it('moves Slack out of Security into the System group', () => {
    expandAll();
    renderSidebar(adminUser);
    expect(link(within(group('System')), 'Slack')).toBeInTheDocument();
    expect(within(group('Identity & access')).queryByRole('link', { name: /Slack/ }))
      .not.toBeInTheDocument();
  });

  it('expands a sub-section on click and persists the id in preferences', () => {
    const { container } = renderSidebar(adminUser);
    const security = within(group('Identity & access'));
    fireEvent.click(security.getByRole('button', { name: 'Expand Identity section' }));

    expect(usePreferencesStore.getState().navExpandedSubgroups).toContain('security-identity');
    expect(security.getByRole('button', { name: 'Collapse Identity section' }))
      .toHaveAttribute('aria-expanded', 'true');
    expect(link(within(subgroupItems(container, 'security-identity')!), 'Users'))
      .toBeInTheDocument();
  });

  it('re-collapses an expanded sub-section on a second click', () => {
    const { container } = renderSidebar(adminUser);
    const security = within(group('Identity & access'));
    fireEvent.click(security.getByRole('button', { name: 'Expand Identity section' }));
    fireEvent.click(security.getByRole('button', { name: 'Collapse Identity section' }));

    expect(usePreferencesStore.getState().navExpandedSubgroups).not.toContain('security-identity');
    expect(subgroupItems(container, 'security-identity')!).toBeEmptyDOMElement();
  });

  it('renders a collapsed sub-section open when it holds the active route', () => {
    // The deep-link case: nothing is expanded, yet the section around the current page opens.
    const { container } = renderSidebar(adminUser, false, '/admin/users');

    expect(
      within(group('Identity & access')).getByRole('button', {
        name: 'Identity section — kept open because it contains the current page',
      }),
    ).toHaveAttribute('aria-expanded', 'true');
    const users = link(within(subgroupItems(container, 'security-identity')!), 'Users');
    expect(users.className).toContain('active');
  });

  it('disables the header of the sub-section holding the active route', () => {
    // Toggling it could not change what is on screen, so advertising it as a live collapse
    // control would be a dead button announcing the wrong action.
    renderSidebar(adminUser, false, '/admin/users');
    const header = within(group('Identity & access')).getByRole('button', {
      name: 'Identity section — kept open because it contains the current page',
    });
    expect(header).toBeDisabled();

    fireEvent.click(header);
    expect(usePreferencesStore.getState().navExpandedSubgroups).toEqual([]);
    expect(header).toHaveAttribute('aria-expanded', 'true');
  });

  it('leaves sibling sub-section headers interactive while one is locked open', () => {
    renderSidebar(adminUser, false, '/admin/users');
    const accessControl = within(group('Identity & access'))
      .getByRole('button', { name: 'Expand Access control section' });
    expect(accessControl).toBeEnabled();
    fireEvent.click(accessControl);
    expect(usePreferencesStore.getState().navExpandedSubgroups)
      .toEqual(['security-access-control']);
  });

  it('drops a sub-section whose items the user cannot see, and its group with it', () => {
    const { container } = renderSidebar(readonlyUser);
    // READONLY manages nothing, so every Connections sub-section — and the group — disappears.
    expect(screen.queryByRole('group', { name: 'Connections' })).not.toBeInTheDocument();
    expect(subgroupItems(container, 'connections-database')).toBeNull();
    // Same for the whole Security group and its Identity sub-section.
    expect(screen.queryByRole('group', { name: 'Identity & access' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Expand Identity section' }))
      .not.toBeInTheDocument();
  });

  it('keeps a single-item sub-section header so positions stay predictable', () => {
    expandAll();
    const { container } = renderSidebar(adminUser);
    expect(
      within(group('Connections')).getByRole('button', { name: 'Collapse Deployments section' }),
    ).toBeInTheDocument();
    expect(subgroupItems(container, 'connections-deployments')!.children.length).toBe(1);
  });

  it('lists the call templates between the API editor and the API requests (#981)', () => {
    expandAll();
    const { container } = renderSidebar(adminUser);
    const api = subgroupItems(container, 'workflow-api')!;
    expect([...api.children].map((item) => item.textContent)).toEqual([
      'API Editor',
      'Call templates',
      'API Requests',
    ]);
  });

  it('lists My access right before Request access (#1451)', () => {
    expandAll();
    const { container } = renderSidebar(readonlyUser);
    const access = subgroupItems(container, 'workflow-access-lifecycle')!;
    const labels = [...access.children].map((item) => item.textContent);
    expect(labels.slice(0, 2)).toEqual(['My access', 'Request access']);
    expect(within(access).getByRole('link', { name: /My access/ })).toHaveAttribute(
      'href',
      '/my-access',
    );
  });

  it('keeps the header of a sub-section a role has whittled down to one item', () => {
    expandAll();
    const { container } = renderSidebar(readonlyUser);
    // READONLY holds QUERY_SUBMIT_SELECT only, so API keeps API Requests and nothing else.
    expect(
      within(group('Workflow')).getByRole('button', { name: 'Collapse API section' }),
    ).toBeInTheDocument();
    const api = subgroupItems(container, 'workflow-api')!;
    expect(api.children.length).toBe(1);
    expect(link(within(api), 'API Requests')).toBeInTheDocument();
  });
});

describe('Sidebar — active highlighting', () => {
  it('highlights only the deepest matching entry when nav paths nest', () => {
    // `/request-groups/reviews` sits under `/request-groups`; a prefix test lit up both.
    expandAll();
    const { container } = renderSidebar(adminUser, false, '/request-groups/reviews');
    const items = within(subgroupItems(container, 'workflow-request-groups')!);
    expect(link(items, 'Group Reviews').className).toContain('active');
    expect(link(items, 'Request Groups').className).not.toContain('active');
  });

  it('highlights the parent entry on its own route', () => {
    expandAll();
    const { container } = renderSidebar(adminUser, false, '/request-groups');
    const items = within(subgroupItems(container, 'workflow-request-groups')!);
    expect(link(items, 'Request Groups').className).toContain('active');
    expect(link(items, 'Group Reviews').className).not.toContain('active');
  });

  it('keeps the parent highlighted on a detail route it alone owns', () => {
    expandAll();
    const { container } = renderSidebar(adminUser, false, '/request-groups/8f3c');
    const items = within(subgroupItems(container, 'workflow-request-groups')!);
    expect(link(items, 'Request Groups').className).toContain('active');
    expect(link(items, 'Group Reviews').className).not.toContain('active');
  });

  it('does not highlight the review queue on the attestation reviews route', () => {
    // Same nesting between two different groups: `/reviews` vs `/reviews/attestations`.
    expandAll();
    const { container } = renderSidebar(adminUser, false, '/reviews/attestations');
    const first = container.querySelectorAll('.af-sidebar-group')[0] as HTMLElement;
    expect(link(within(first), 'Review queue').className).not.toContain('active');
    const lifecycle = within(subgroupItems(container, 'workflow-access-lifecycle')!);
    expect(link(lifecycle, 'Attestation reviews').className).toContain('active');
  });

  it('locks open only the sub-section owning the deepest match', () => {
    const security = 'Identity & access';
    renderSidebar(adminUser, false, '/reviews/attestations');
    expect(
      within(group('Workflow')).getByRole('button', {
        name: 'Access & lifecycle section — kept open because it contains the current page',
      }),
    ).toBeDisabled();
    expect(
      within(group(security)).getByRole('button', { name: 'Expand Identity section' }),
    ).toBeEnabled();
  });
});

describe('Sidebar — icon rail (AF-837)', () => {
  it('hides group and sub-section headers and flattens every item', () => {
    const { container } = renderSidebar(adminUser, true);
    expect(screen.queryByText('Workflow')).not.toBeInTheDocument();
    expect(screen.queryByText('Identity & access')).not.toBeInTheDocument();
    expect(container.querySelector('.af-sidebar-subgroup')).toBeNull();
    expect(container.querySelectorAll('button[aria-expanded]').length).toBe(0);
    // Every link is still reachable, just unlabelled.
    expect(container.querySelector('a[href="/admin/users"]')).toBeInTheDocument();
    expect(container.querySelector('a[href="/editor"]')).toBeInTheDocument();
  });

  it('separates each block with a divider line (one fewer than the block count)', () => {
    const { container } = renderSidebar(adminUser, true);
    // general + 6 workflow + settings + 3 connections + 4 security + system items + system AI = 17.
    expect(container.querySelectorAll('.af-sidebar-group').length).toBe(17);
    expect(container.querySelectorAll('.af-sidebar-divider-line').length).toBe(16);
  });

  it('ignores the collapsed sub-section preference — the rail never hides items', () => {
    // Nothing is expanded, yet every link is still on the rail.
    const { container } = renderSidebar(adminUser, true);
    expect(container.querySelector('a[href="/admin/users"]')).toBeInTheDocument();
    expect(container.querySelector('a[href="/admin/ai-configs"]')).toBeInTheDocument();
  });
});

describe('Sidebar — deployment governance (#696)', () => {
  it('shows the three deployment entries for an admin', () => {
    expandAll();
    renderSidebar(adminUser);
    expect(link(screen, 'Deployments')).toBeInTheDocument();
    expect(link(screen, 'Version Matrix')).toBeInTheDocument();
    expect(link(screen, 'Deployment Pipelines')).toBeInTheDocument();
  });

  it('shows the version matrix to a REVIEWER but not the pipelines admin page', () => {
    expandAll();
    renderSidebar({
      ...readonlyUser,
      role: 'REVIEWER',
      permissions: SYSTEM_ROLE_PERMISSIONS.REVIEWER,
    });
    // The version matrix is any-of MANAGE / REVIEW / QUERY_ADMIN, so DEPLOYMENT_REVIEW is enough.
    expect(link(screen, 'Version Matrix')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Deployment Pipelines/ })).not.toBeInTheDocument();
  });

  it('hides the version matrix and pipelines from a READONLY user', () => {
    expandAll();
    renderSidebar(readonlyUser);
    expect(screen.queryByRole('link', { name: /Version Matrix/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Deployment Pipelines/ })).not.toBeInTheDocument();
    // Deployments list rides on QUERY_SUBMIT_SELECT, which READONLY has.
    expect(link(screen, 'Deployments')).toBeInTheDocument();
  });
});

describe('Sidebar — deployment metrics (#987)', () => {
  const only = (permissions: AuthUser['permissions']) => ({ ...readonlyUser, permissions });

  it.each([['DEPLOYMENT_PIPELINE_MANAGE'], ['DEPLOYMENT_REVIEW'], ['QUERY_ADMIN']] as const)(
    'shows the metrics entry to a %s holder',
    (permission) => {
      expandAll();
      renderSidebar(only([...SYSTEM_ROLE_PERMISSIONS.READONLY, permission]));
      expect(link(screen, 'Deployment Metrics')).toBeInTheDocument();
    },
  );

  it('hides the metrics entry without any of the three permissions', () => {
    expandAll();
    renderSidebar(readonlyUser);
    expect(screen.queryByRole('link', { name: /Deployment Metrics/ })).not.toBeInTheDocument();
  });
});

describe('Sidebar — schema changes (#883)', () => {
  it('shows the change sets and drift entries to an admin', () => {
    expandAll();
    renderSidebar(adminUser);
    expect(link(screen, 'Change sets')).toHaveAttribute('href', '/schema-change-sets');
    expect(link(screen, 'Schema drift')).toHaveAttribute('href', '/schema-drift');
  });

  it('hides both entries from a user without SCHEMA_CHANGE_MANAGE', () => {
    expandAll();
    renderSidebar({ ...readonlyUser, role: 'REVIEWER', permissions: SYSTEM_ROLE_PERMISSIONS.REVIEWER });
    expect(screen.queryByRole('link', { name: /Change sets/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Schema drift/ })).not.toBeInTheDocument();
  });
});

describe('Sidebar — service accounts (#875)', () => {
  it('shows the Service accounts entry under Identity to an admin, after Roles', () => {
    expandAll();
    const { container } = renderSidebar(adminUser);
    expect(link(screen, 'Service accounts')).toHaveAttribute('href', '/admin/service-accounts');
    const hrefs = [...container.querySelectorAll('a[href^="/admin/"]')].map((a) => a.getAttribute('href'));
    expect(hrefs.indexOf('/admin/service-accounts')).toBe(hrefs.indexOf('/admin/roles') + 1);
  });

  it('hides the entry from a user without SERVICE_ACCOUNT_MANAGE', () => {
    expandAll();
    renderSidebar({
      ...readonlyUser,
      role: 'REVIEWER',
      permissions: SYSTEM_ROLE_PERMISSIONS.REVIEWER,
    });
    expect(screen.queryByRole('link', { name: /Service accounts/ })).not.toBeInTheDocument();
  });
});

describe('Sidebar — access simulation (#1066)', () => {
  it('shows the Access simulation entry in Access control, after Privileged access', () => {
    expandAll();
    const { container } = renderSidebar(adminUser);
    expect(link(screen, 'Access simulation')).toHaveAttribute('href', '/admin/access-simulations');
    const hrefs = [...container.querySelectorAll('a[href^="/admin/"]')].map((a) => a.getAttribute('href'));
    expect(hrefs.indexOf('/admin/access-simulations')).toBe(
      hrefs.indexOf('/admin/privileged-access') + 1,
    );
  });

  it('shows the entry to an auditor holding ACCESS_USAGE_REPORT_VIEW', () => {
    expandAll();
    renderSidebar({ ...readonlyUser, role: 'AUDITOR', permissions: ['ACCESS_USAGE_REPORT_VIEW'] });
    expect(link(screen, 'Access simulation')).toHaveAttribute('href', '/admin/access-simulations');
  });

  it('hides the entry from an analyst', () => {
    expandAll();
    renderSidebar({ ...readonlyUser, role: 'ANALYST', permissions: SYSTEM_ROLE_PERMISSIONS.ANALYST });
    expect(screen.queryByRole('link', { name: /Access simulation/ })).not.toBeInTheDocument();
  });
});

describe('Sidebar — unified review queue (#772)', () => {
  it('renders exactly one review entry, in the top group, for a user holding every review permission', () => {
    const { container } = renderSidebar({
      ...readonlyUser,
      role: 'REVIEWER',
      permissions: SYSTEM_ROLE_PERMISSIONS.REVIEWER,
    });
    expect(screen.getAllByRole('link', { name: /Review queue/ })).toHaveLength(1);
    // The pre-#772 per-queue entries are gone.
    expect(screen.queryByRole('link', { name: /API Reviews|Deployment Reviews/ }))
      .not.toBeInTheDocument();
    const first = container.querySelectorAll('.af-sidebar-group')[0] as HTMLElement;
    expect(link(within(first), 'Review queue')).toHaveAttribute('href', '/reviews');
  });

  it.each([
    ['QUERY_REVIEW'],
    ['API_REQUEST_REVIEW'],
    ['DEPLOYMENT_REVIEW'],
  ] as const)('shows the review queue to a user holding only %s', (permission) => {
    renderSidebar({ ...readonlyUser, permissions: ['QUERY_SUBMIT_SELECT', permission] });
    expect(link(screen, 'Review queue')).toBeInTheDocument();
  });

  it('hides the review queue from a user holding no review permission', () => {
    renderSidebar(readonlyUser);
    expect(screen.queryByRole('link', { name: /Review queue/ })).not.toBeInTheDocument();
  });

  it('shows the pending badge on the review entry', () => {
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={['/dashboard']}>
          <Sidebar
            user={adminUser}
            pendingCount={7}
            collapsed={false}
            onToggle={() => undefined}
            mobileOpen={false}
            onMobileClose={() => undefined}
          />
        </MemoryRouter>
      </QueryClientProvider>,
    );
    expect(link(screen, 'Review queue').querySelector('.af-sidebar-badge')).toHaveTextContent('7');
  });

  describe('governance-domain visibility (#926)', () => {
    /** The admin user with the organization's two domain flags set explicitly. */
    function withDomains(apis: boolean, deployments: boolean): AuthUser {
      return { ...adminUser, governs_apis: apis, governs_deployments: deployments };
    }

    it('hides the API sub-sections when the organization governs no APIs', () => {
      expandAll();
      const { container } = renderSidebar(withDomains(false, true));

      expect(subgroupItems(container, 'workflow-api')).toBeNull();
      expect(subgroupItems(container, 'connections-api')).toBeNull();
      // The deployment sub-sections are untouched.
      expect(subgroupItems(container, 'workflow-deployments')).not.toBeNull();
      expect(subgroupItems(container, 'connections-deployments')).not.toBeNull();
    });

    it('hides the deployment sub-sections when the organization governs no deployments', () => {
      expandAll();
      const { container } = renderSidebar(withDomains(true, false));

      expect(subgroupItems(container, 'workflow-deployments')).toBeNull();
      expect(subgroupItems(container, 'connections-deployments')).toBeNull();
      expect(subgroupItems(container, 'workflow-api')).not.toBeNull();
      expect(subgroupItems(container, 'connections-api')).not.toBeNull();
    });

    it('keeps the always-on database sub-sections when neither domain is governed', () => {
      expandAll();
      const { container } = renderSidebar(withDomains(false, false));

      expect(subgroupItems(container, 'workflow-database')).not.toBeNull();
      expect(subgroupItems(container, 'connections-database')).not.toBeNull();
      expect(subgroupItems(container, 'workflow-api')).toBeNull();
      expect(subgroupItems(container, 'workflow-deployments')).toBeNull();
      // The unified review hub is permission-gated only, so it never disappears with a domain.
      expect(link(screen, 'Reviews')).toBeInTheDocument();
    });

    it('shows both domains for a session issued before the flags existed', () => {
      expandAll();
      // `adminUser` carries neither flag — exactly a pre-#926 token.
      const { container } = renderSidebar(adminUser);

      expect(subgroupItems(container, 'workflow-api')).not.toBeNull();
      expect(subgroupItems(container, 'workflow-deployments')).not.toBeNull();
    });

    it('offers the governance-domains settings page to a setup-progress admin', () => {
      renderSidebar(adminUser);
      expect(link(within(group('System')), 'Governance domains')).toBeInTheDocument();
    });

    it('hides the governance-domains settings page from a read-only user', () => {
      renderSidebar(readonlyUser);
      expect(screen.queryByText('Governance domains')).not.toBeInTheDocument();
    });
  });

  describe('self-service surface visibility', () => {
    const SELF_SERVICE = ['/access-requests', '/admin/access-requests', '/lifecycle/erasure', '/lifecycle/erasure-reviews'];

    /** Every nav link's href, across all (expanded) sub-sections. */
    function hrefs(container: HTMLElement): string[] {
      return Array.from(container.querySelectorAll('a')).map((a) => a.getAttribute('href') ?? '');
    }

    it('brings a switched-off review page back while its queue holds requests', async () => {
      expandAll();
      switchedOff.erasureQueue.mockResolvedValue({ ...emptyPage, total_elements: 1, total_pages: 1 });
      const { container } = renderSidebar({ ...adminUser, offers_erasure_requests: false });

      await waitFor(() => expect(hrefs(container)).toContain('/lifecycle/erasure-reviews'));
      expect(hrefs(container)).not.toContain('/lifecycle/erasure');
      expect(switchedOff.erasureQueue).toHaveBeenCalledWith({ size: 1 });
    });

    it('keeps Request erasure while the user has erasure requests of their own', async () => {
      expandAll();
      switchedOff.myErasures.mockResolvedValue({ ...emptyPage, total_elements: 2, total_pages: 1 });
      const { container } = renderSidebar({ ...adminUser, offers_erasure_requests: false });

      await waitFor(() => expect(hrefs(container)).toContain('/lifecycle/erasure'));
      expect(hrefs(container)).not.toContain('/lifecycle/erasure-reviews');
    });

    it('offers all four entries for a session that predates the flags', () => {
      expandAll();
      const { container } = renderSidebar(adminUser);
      expect(hrefs(container)).toEqual(expect.arrayContaining(SELF_SERVICE));
    });

    it('hides Request access and the access-request review page when access requests are off', () => {
      expandAll();
      const { container } = renderSidebar({ ...adminUser, offers_access_requests: false });
      const shown = hrefs(container);
      expect(shown).not.toContain('/access-requests');
      expect(shown).not.toContain('/admin/access-requests');
      expect(shown).toContain('/lifecycle/erasure');
      expect(shown).toContain('/lifecycle/erasure-reviews');
      // Siblings in the same sub-sections stay.
      expect(shown).toContain('/reviews/attestations');
      expect(shown).toContain('/admin/review-plans');
    });

    it('hides Request erasure and the erasure review page when erasure requests are off', () => {
      expandAll();
      const { container } = renderSidebar({ ...adminUser, offers_erasure_requests: false });
      const shown = hrefs(container);
      expect(shown).not.toContain('/lifecycle/erasure');
      expect(shown).not.toContain('/lifecycle/erasure-reviews');
      expect(shown).toContain('/access-requests');
      expect(shown).toContain('/admin/access-requests');
    });

    it('hides all four with both surfaces off', () => {
      expandAll();
      const { container } = renderSidebar({
        ...adminUser,
        offers_access_requests: false,
        offers_erasure_requests: false,
      });
      const shown = hrefs(container);
      for (const href of SELF_SERVICE) expect(shown).not.toContain(href);
    });
  });
});

describe('Sidebar — governance presets (#1436)', () => {
  it('shows the entry under System to an admin', () => {
    renderSidebar(adminUser);
    expect(link(within(group('System')), 'Governance presets')).toHaveAttribute(
      'href',
      '/admin/governance-presets',
    );
  });

  it('hides it from a user missing one of the three permissions', () => {
    renderSidebar({
      ...adminUser,
      permissions: SYSTEM_ROLE_PERMISSIONS.ADMIN.filter((p) => p !== 'ROUTING_POLICY_MANAGE'),
    });
    expect(screen.queryByText('Governance presets')).not.toBeInTheDocument();
  });
});

describe('Sidebar — SQL review rulesets (#865)', () => {
  it('shows the SQL review entry under Access control to an admin', () => {
    expandAll();
    renderSidebar(adminUser);
    const entry = link(screen, 'SQL review');
    expect(entry).toBeInTheDocument();
    expect(entry).toHaveAttribute('href', '/admin/sql-review');
  });

  it('hides the entry from a REVIEWER, who lacks SQL_REVIEW_MANAGE', () => {
    expandAll();
    renderSidebar({
      ...readonlyUser,
      role: 'REVIEWER',
      permissions: SYSTEM_ROLE_PERMISSIONS.REVIEWER,
    });
    expect(screen.queryByRole('link', { name: /SQL review/ })).not.toBeInTheDocument();
  });
});

describe('Sidebar — pinned pages', () => {
  beforeEach(() => {
    usePreferencesStore.setState({ navPinned: [] });
  });

  it('pins a page from its row and lists it under Pinned', () => {
    expandAll();
    renderSidebar(adminUser);
    expect(screen.queryByRole('group', { name: 'Pinned' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Pin Users' }));

    expect(usePreferencesStore.getState().navPinned).toEqual(['users']);
    expect(link(within(group('Pinned')), 'Users')).toHaveAttribute('href', '/admin/users');
    expect(screen.getAllByRole('button', { name: 'Unpin Users' })[0])
      .toHaveAttribute('aria-pressed', 'true');
  });

  it('unpins a page and drops the Pinned group when it empties', () => {
    usePreferencesStore.setState({ navPinned: ['users'] });
    renderSidebar(adminUser);
    fireEvent.click(within(group('Pinned')).getByRole('button', { name: 'Unpin Users' }));
    expect(usePreferencesStore.getState().navPinned).toEqual([]);
    expect(screen.queryByRole('group', { name: 'Pinned' })).not.toBeInTheDocument();
  });

  it('offers no pin on the always-visible entries and ignores ids the user cannot see', () => {
    usePreferencesStore.setState({ navPinned: ['dashboard', 'users', 'gone'] });
    renderSidebar(readonlyUser);
    expect(screen.queryByRole('button', { name: /Pin Dashboard/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('group', { name: 'Pinned' })).not.toBeInTheDocument();
  });

  it('shows pinned pages as their own block on the collapsed rail, without pin buttons', () => {
    usePreferencesStore.setState({ navPinned: ['users'] });
    const { container } = renderSidebar(adminUser, true, '/admin/users');
    expect(container.querySelectorAll('a[href="/admin/users"]')).toHaveLength(2);
    expect(screen.queryByRole('button', { name: /Unpin/ })).not.toBeInTheDocument();
    expect(container.querySelector('a[href="/admin/users"]')).toHaveAttribute('aria-label', 'Users');
  });
});

describe('Network zones entry', () => {
  const identity = ((key: string) => key) as unknown as TFunction;
  const withOnly = (permission: Permission): AuthUser => ({
    ...readonlyUser,
    permissions: [permission],
  });
  const showsNetworkZones = (user: AuthUser) =>
    flattenNav(visibleNavGroups(buildNavGroups(identity), user, NO_SWITCHED_OFF_WORK)).some(
      (e) => e.item.to === '/admin/network-zones',
    );

  it('follows NETWORK_ZONE_MANAGE, the permission the backend checks, not SSO_CONFIGURE', () => {
    expect(showsNetworkZones(withOnly('NETWORK_ZONE_MANAGE'))).toBe(true);
    expect(showsNetworkZones(withOnly('SSO_CONFIGURE'))).toBe(false);
  });
});
