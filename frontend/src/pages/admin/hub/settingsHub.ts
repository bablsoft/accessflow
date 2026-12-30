import type { NavItem, VisibleNavGroup } from '@/components/common/navModel';
import type { ConfigurationArea, ConfigurationCheckup } from '@/types/api';

/**
 * Nav item id → the hub card's one-line description. Kept out of the nav tree itself, which the
 * help-corpus generator reads as data. `settingsHub.test.ts` fails when a sidebar entry the hub
 * covers has no line here.
 */
export const HUB_DESCRIPTION_KEYS: Readonly<Record<string, string>> = {
  datasources: 'admin.hub.descriptions.datasources',
  connectors: 'admin.hub.descriptions.connectors',
  drivers: 'admin.hub.descriptions.drivers',
  'api-connectors': 'admin.hub.descriptions.api_connectors',
  'deployment-pipelines': 'admin.hub.descriptions.deployment_pipelines',
  users: 'admin.hub.descriptions.users',
  groups: 'admin.hub.descriptions.groups',
  roles: 'admin.hub.descriptions.roles',
  'service-accounts': 'admin.hub.descriptions.service_accounts',
  saml: 'admin.hub.descriptions.saml',
  oauth2: 'admin.hub.descriptions.oauth2',
  scim: 'admin.hub.descriptions.scim',
  'access-requests': 'admin.hub.descriptions.access_requests',
  'review-plans': 'admin.hub.descriptions.review_plans',
  'routing-policies': 'admin.hub.descriptions.routing_policies',
  'decision-hooks': 'admin.hub.descriptions.decision_hooks',
  'sql-review': 'admin.hub.descriptions.sql_review',
  'network-zones': 'admin.hub.descriptions.network_zones',
  'over-provisioned-access': 'admin.hub.descriptions.over_provisioned_access',
  'privileged-access': 'admin.hub.descriptions.privileged_access',
  'access-simulation': 'admin.hub.descriptions.access_simulation',
  'break-glass': 'admin.hub.descriptions.break_glass',
  'data-classifications': 'admin.hub.descriptions.data_classifications',
  lifecycle: 'admin.hub.descriptions.lifecycle',
  attestation: 'admin.hub.descriptions.attestation',
  audit: 'admin.hub.descriptions.audit',
  'audit-sinks': 'admin.hub.descriptions.audit_sinks',
  auditor: 'admin.hub.descriptions.auditor',
  'configuration-checkup': 'admin.hub.descriptions.configuration_checkup',
  'datasource-health': 'admin.hub.descriptions.datasource_health',
  anomalies: 'admin.hub.descriptions.anomalies',
  channels: 'admin.hub.descriptions.channels',
  slack: 'admin.hub.descriptions.slack',
  languages: 'admin.hub.descriptions.languages',
  'governance-domains': 'admin.hub.descriptions.governance_domains',
  'governance-presets': 'admin.hub.descriptions.governance_presets',
  ai: 'admin.hub.descriptions.ai',
  'ai-analyses': 'admin.hub.descriptions.ai_analyses',
  langfuse: 'admin.hub.descriptions.langfuse',
  'help-agent': 'admin.hub.descriptions.help_agent',
  organizations: 'admin.hub.descriptions.organizations',
  jobs: 'admin.hub.descriptions.jobs',
};

/** The card each checkup area is shown on; `null` where no single page configures it. */
export const AREA_NAV_ID: Readonly<Record<ConfigurationArea, string | null>> = {
  SYSTEM: null,
  DATASOURCES: 'datasources',
  CONNECTORS: 'connectors',
  REVIEW_PLANS: 'review-plans',
  AI_CONFIGS: 'ai',
  NOTIFICATION_CHANNELS: 'channels',
  AUDIT_SINKS: 'audit-sinks',
  SAML: 'saml',
  SCIM: 'scim',
};

const COVERED_NAV_IDS = new Set(Object.values(AREA_NAV_ID));

/** Whether the checkup can say anything about this card at all. */
export function hasCheckupArea(navId: string): boolean {
  return COVERED_NAV_IDS.has(navId);
}

export type HubCardStatus = 'attention' | 'configured' | 'not_configured';

/**
 * A card's pill, or `undefined` for none. A failed critical or warning check outranks the area's
 * own state; an informational one does not. An area nobody could report on stays without a pill
 * rather than claiming to be unconfigured.
 */
export function cardStatus(
  navId: string,
  checkup: ConfigurationCheckup | undefined,
): HubCardStatus | undefined {
  if (!checkup) return undefined;
  const needsAttention = checkup.checks.some(
    (c) => AREA_NAV_ID[c.area] === navId && c.status === 'FAILED' && c.severity !== 'INFO',
  );
  if (needsAttention) return 'attention';
  const state = checkup.areas.find((a) => AREA_NAV_ID[a.area] === navId);
  if (!state) return undefined;
  return state.configured ? 'configured' : 'not_configured';
}

/**
 * The cards matching `query`, case-insensitively, by label or description. A query matching a
 * group or sub-section heading keeps everything under it.
 */
export function filterHub(
  groups: VisibleNavGroup[],
  query: string,
  describe: (item: NavItem) => string,
): VisibleNavGroup[] {
  const needle = query.trim().toLowerCase();
  if (needle === '') return groups;
  const matches = (text: string | undefined) =>
    text !== undefined && text.toLowerCase().includes(needle);
  const itemMatches = (item: NavItem) => matches(item.label) || matches(describe(item));
  return groups
    .map((g) =>
      matches(g.label)
        ? g
        : {
            ...g,
            items: g.items.filter(itemMatches),
            subgroups: g.subgroups
              .map((s) => (matches(s.label) ? s : { ...s, items: s.items.filter(itemMatches) }))
              .filter((s) => s.items.length > 0),
          },
    )
    .filter((g) => g.items.length > 0 || g.subgroups.length > 0);
}
