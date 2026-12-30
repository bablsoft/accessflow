import { describe, expect, it } from 'vitest';
import type { TFunction } from 'i18next';
import type { AuthUser } from '@/api/auth';
import { flattenNav, hubGroups, visibleNavGroups, type NavItem } from '@/components/common/navModel';
import { buildNavGroups } from '@/components/common/Sidebar';
import i18n from '@/i18n';
import en from '@/locales/en.json';
import type {
  ConfigurationArea,
  ConfigurationCheckResult,
  ConfigurationCheckup,
} from '@/types/api';
import { PERMISSIONS } from '@/utils/permissions';
import {
  AREA_NAV_ID,
  cardStatus,
  filterHub,
  hasCheckupArea,
  HUB_DESCRIPTION_KEYS,
} from '../settingsHub';
import { NO_SWITCHED_OFF_WORK } from '@/hooks/useSwitchedOffSurfaceWork';

const everything = {
  permissions: [...PERMISSIONS],
  platform_admin: true,
  governs_apis: true,
  governs_deployments: true,
} as unknown as AuthUser;

const t = i18n.t.bind(i18n) as TFunction;
const groups = hubGroups(visibleNavGroups(buildNavGroups(t), everything, NO_SWITCHED_OFF_WORK));
const ids = flattenNav(groups).map((e) => e.item.id);
const describeItem = (item: NavItem) => t(HUB_DESCRIPTION_KEYS[item.id] ?? '');
const search = (query: string) =>
  flattenNav(filterHub(groups, query, describeItem)).map((e) => e.item.id);

describe('hub descriptions', () => {
  it('covers exactly the sidebar entries of the hub — add a line for a new entry', () => {
    expect(ids.length).toBeGreaterThan(30);
    expect(Object.keys(HUB_DESCRIPTION_KEYS).sort()).toEqual([...ids].sort());
  });

  it('points every entry at its own existing text', () => {
    const texts: Record<string, string> = en.admin.hub.descriptions;
    const prefix = 'admin.hub.descriptions.';
    const used = Object.values(HUB_DESCRIPTION_KEYS).map((key) => {
      expect(key.startsWith(prefix)).toBe(true);
      return key.slice(prefix.length);
    });
    expect(used.sort()).toEqual(Object.keys(texts).sort());
  });
});

describe('AREA_NAV_ID', () => {
  it('maps every area but SYSTEM to a card that exists', () => {
    const { SYSTEM, ...rest } = AREA_NAV_ID;
    expect(SYSTEM).toBeNull();
    for (const navId of Object.values(rest)) expect(ids).toContain(navId);
  });

  it('knows which cards the checkup covers', () => {
    expect(hasCheckupArea('review-plans')).toBe(true);
    expect(hasCheckupArea('audit')).toBe(false);
  });
});

const check = (over: Partial<ConfigurationCheckResult>): ConfigurationCheckResult => ({
  code: 'DATASOURCE_NO_REVIEW_PLAN',
  area: 'DATASOURCES',
  severity: 'WARNING',
  status: 'FAILED',
  finding_count: 1,
  findings: [{ args: {} }],
  ...over,
});

const checkup = (
  areas: Partial<Record<ConfigurationArea, boolean>>,
  checks: ConfigurationCheckResult[] = [],
): ConfigurationCheckup => ({
  evaluated_at: '2026-12-29T09:14:00Z',
  summary: { critical: 0, warning: 0, info: 0 },
  areas: Object.entries(areas).map(([area, configured]) => ({
    area: area as ConfigurationArea,
    configured,
  })),
  checks,
});

describe('cardStatus', () => {
  it('reports the state of the area', () => {
    const c = checkup({ DATASOURCES: true, SAML: false });
    expect(cardStatus('datasources', c)).toBe('configured');
    expect(cardStatus('saml', c)).toBe('not_configured');
  });

  it.each(['CRITICAL', 'WARNING'] as const)('puts a failed %s check first', (severity) => {
    expect(cardStatus('datasources', checkup({ DATASOURCES: true }, [check({ severity })]))).toBe(
      'attention',
    );
    // Nothing is set up, and that is the finding: no active notification channel.
    expect(cardStatus('datasources', checkup({ DATASOURCES: false }, [check({ severity })]))).toBe(
      'attention',
    );
  });

  it.each([
    ['an informational failure', check({ severity: 'INFO' })],
    ['a passed check', check({ status: 'PASSED' })],
    ['a check that could not run', check({ status: 'ERROR' })],
    ['another area', check({ area: 'SAML' })],
    ['an area without a card', check({ area: 'SYSTEM', severity: 'CRITICAL' })],
  ])('is not worried by %s', (_, result) => {
    expect(cardStatus('datasources', checkup({ DATASOURCES: true }, [result]))).toBe('configured');
  });

  it('says nothing without a checkup, for an uncovered card, or for an area nobody reported', () => {
    expect(cardStatus('datasources', undefined)).toBeUndefined();
    expect(cardStatus('audit', checkup({ DATASOURCES: true }))).toBeUndefined();
    expect(cardStatus('datasources', checkup({}, [check({ status: 'ERROR' })]))).toBeUndefined();
  });
});

describe('filterHub', () => {
  it('returns everything for a blank query', () => {
    expect(filterHub(groups, '   ', describeItem)).toBe(groups);
  });

  it('matches a label, whatever the case', () => {
    expect(search('LANGFUSE')).toEqual(['langfuse']);
  });

  it('matches a description', () => {
    expect(t('nav.audit_sinks')).not.toContain('SIEM');
    expect(search('siem')).toEqual(['audit-sinks']);
  });

  it('keeps everything under a matching group heading', () => {
    const governance = groups.find((g) => g.id === 'governance')!;
    expect(search('Governance & audit')).toEqual(flattenNav([governance]).map((e) => e.item.id));
  });

  it('keeps everything under a matching sub-section heading, and nothing else of its group', () => {
    expect(search('Audit & compliance')).toEqual(['audit', 'audit-sinks', 'auditor']);
  });

  it('drops groups and sub-sections left empty', () => {
    expect(filterHub(groups, 'langfuse', describeItem).map((g) => g.id)).toEqual(['system']);
    expect(filterHub(groups, 'no such setting', describeItem)).toEqual([]);
  });
});
