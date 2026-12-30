import { describe, expect, it } from 'vitest';
import type { AuthUser } from '@/api/auth';
import {
  activeNavEntry,
  flattenNav,
  hubGroups,
  isSettingsHub,
  visibleNavGroups,
  type NavGroup,
} from '../navModel';

const user = (over: Partial<AuthUser> = {}): AuthUser => ({
  id: 'u',
  email: 'u@example.com',
  display_name: 'U',
  role: 'ANALYST',
  role_id: null,
  permissions: ['QUERY_SUBMIT_SELECT'],
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
  ...over,
});

const groups: NavGroup[] = [
  { id: 'general', items: [{ id: 'reviews', to: '/reviews', label: 'Reviews', icon: null, permissions: ['QUERY_SUBMIT_SELECT'] }] },
  {
    id: 'work',
    label: 'Work',
    subgroups: [
      {
        id: 'db',
        label: 'Database',
        items: [
          { id: 'att', to: '/reviews/attestations', label: 'Attestations', icon: null, permissions: ['QUERY_SUBMIT_SELECT'] },
          { id: 'ds', to: '/datasources', label: 'Datasources', icon: null, permissions: ['DATASOURCE_MANAGE'] },
        ],
      },
      {
        id: 'api',
        label: 'API',
        domain: 'apis',
        items: [{ id: 'api', to: '/api-requests', label: 'API requests', icon: null, permissions: ['QUERY_SUBMIT_SELECT'] }],
      },
    ],
  },
  { id: 'platform', label: 'Platform', items: [{ id: 'orgs', to: '/admin/organizations', label: 'Orgs', icon: null, permissions: [], platformAdmin: true }] },
  { id: 'empty' },
];

describe('visibleNavGroups', () => {
  it('filters by permission and drops empty sub-sections and groups', () => {
    const visible = visibleNavGroups(groups, user());
    expect(visible.map((g) => g.id)).toEqual(['general', 'work']);
    expect(flattenNav(visible).map((e) => e.item.id)).toEqual(['reviews', 'att', 'api']);
  });

  it('shows platform entries to platform admins and hides a disabled governance domain', () => {
    const visible = visibleNavGroups(
      groups,
      user({ platform_admin: true, governs_apis: false }),
    );
    const ids = flattenNav(visible).map((e) => e.item.id);
    expect(ids).toContain('orgs');
    expect(ids).not.toContain('api');
  });

  it('hides an item whose own surface is switched off, keeping its siblings', () => {
    const lifecycle: NavGroup[] = [
      {
        id: 'work',
        label: 'Work',
        subgroups: [
          {
            id: 'lifecycle',
            label: 'Lifecycle',
            items: [
              { id: 'req', to: '/access-requests', label: 'Request access', icon: null, permissions: ['QUERY_SUBMIT_SELECT'], domain: 'accessRequests' },
              { id: 'era', to: '/lifecycle/erasure', label: 'Request erasure', icon: null, permissions: ['QUERY_SUBMIT_SELECT'], domain: 'erasureRequests' },
              { id: 'att', to: '/reviews/attestations', label: 'Attestations', icon: null, permissions: ['QUERY_SUBMIT_SELECT'] },
            ],
          },
          {
            id: 'only-erasure',
            label: 'Only erasure',
            items: [
              { id: 'era2', to: '/lifecycle/erasure-reviews', label: 'Erasure review', icon: null, permissions: ['QUERY_SUBMIT_SELECT'], domain: 'erasureRequests' },
            ],
          },
        ],
      },
    ];
    const ids = (u: AuthUser) => flattenNav(visibleNavGroups(lifecycle, u)).map((e) => e.item.id);

    expect(ids(user())).toEqual(['req', 'era', 'att', 'era2']);
    expect(ids(user({ offers_access_requests: false }))).toEqual(['era', 'att', 'era2']);
    const noErasure = visibleNavGroups(lifecycle, user({ offers_erasure_requests: false }));
    expect(flattenNav(noErasure).map((e) => e.item.id)).toEqual(['req', 'att']);
    // A sub-section emptied by the item-level filter is dropped like any other empty one.
    expect(noErasure[0]?.subgroups.map((s) => s.id)).toEqual(['lifecycle']);
  });

  it('never reveals a switched-on item the user lacks the permission for', () => {
    const one: NavGroup[] = [
      { id: 'g', items: [{ id: 'adm', to: '/admin/access-requests', label: 'Access requests', icon: null, permissions: ['ACCESS_REQUEST_REVIEW'], domain: 'accessRequests' }] },
    ];
    expect(visibleNavGroups(one, user({ offers_access_requests: true }))).toEqual([]);
  });

  it('brings a switched-off reviewer queue back only while it holds pending work', () => {
    const queues: NavGroup[] = [
      {
        id: 'g',
        items: [
          { id: 'queue', to: '/lifecycle/erasure-reviews', label: 'Erasure review', icon: null, permissions: ['ERASURE_REVIEW'], domain: 'erasureRequests', showWhilePending: true },
          { id: 'form', to: '/lifecycle/erasure', label: 'Request erasure', icon: null, permissions: ['ERASURE_REVIEW'], domain: 'erasureRequests' },
        ],
      },
    ];
    const reviewer = user({ permissions: ['ERASURE_REVIEW'], offers_erasure_requests: false });
    const ids = (pending: { erasureRequests?: boolean }) =>
      flattenNav(visibleNavGroups(queues, reviewer, pending)).map((e) => e.item.id);

    expect(ids({})).toEqual([]);
    expect(ids({ erasureRequests: false })).toEqual([]);
    // Pending work reveals the queue, never the request form beside it.
    expect(ids({ erasureRequests: true })).toEqual(['queue']);
    // Pending work grants nothing: the permission still decides.
    expect(
      visibleNavGroups(queues, user({ offers_erasure_requests: false }), { erasureRequests: true }),
    ).toEqual([]);
  });
});

describe('settings hub scope (#1465)', () => {
  it('leaves out only the general and workflow groups, so a new group joins by itself', () => {
    const all = [
      ...groups,
      { id: 'workflow', items: groups[0]!.items },
      { id: 'brand-new', items: groups[0]!.items },
    ];
    const visible = visibleNavGroups(all, user({ platform_admin: true }));
    expect(hubGroups(visible).map((g) => g.id)).toEqual(['work', 'platform', 'brand-new']);
  });

  it('tells the hub apart from the pages below it', () => {
    expect(isSettingsHub('/admin')).toBe(true);
    expect(isSettingsHub('/admin/')).toBe(true);
    expect(isSettingsHub('/admin/users')).toBe(false);
    expect(isSettingsHub('/administrators')).toBe(false);
  });
});

describe('requireAllPermissions (#1436)', () => {
  const allOf: NavGroup[] = [
    {
      id: 'system',
      items: [
        {
          id: 'presets',
          to: '/admin/governance-presets',
          label: 'Presets',
          icon: null,
          permissions: ['REVIEW_PLAN_MANAGE', 'SQL_REVIEW_MANAGE'],
          requireAllPermissions: true,
        },
      ],
    },
  ];

  it('hides the entry until the user holds every listed permission', () => {
    expect(visibleNavGroups(allOf, user({ permissions: ['REVIEW_PLAN_MANAGE'] }))).toEqual([]);
    expect(
      flattenNav(
        visibleNavGroups(allOf, user({ permissions: ['REVIEW_PLAN_MANAGE', 'SQL_REVIEW_MANAGE'] })),
      ).map((e) => e.item.id),
    ).toEqual(['presets']);
  });
});

describe('flattenNav / activeNavEntry', () => {
  const entries = flattenNav(visibleNavGroups(groups, user()));

  it('carries the headings each destination sits under', () => {
    expect(entries[0]?.groupLabel).toBeUndefined();
    expect(entries[0]?.subLabel).toBeUndefined();
    expect(entries[1]).toMatchObject({ groupLabel: 'Work', subLabel: 'Database' });
  });

  it('picks the most specific match, including for nested detail routes', () => {
    expect(activeNavEntry(entries, '/reviews')?.item.id).toBe('reviews');
    expect(activeNavEntry(entries, '/reviews/attestations/7')?.item.id).toBe('att');
    expect(activeNavEntry(entries, '/reviewsx')).toBeNull();
  });
});
