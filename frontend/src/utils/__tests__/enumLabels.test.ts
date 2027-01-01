import { describe, expect, it } from 'vitest';
import type { TFunction } from 'i18next';
import i18n from '@/i18n';
import {
  accessGrantStatusLabel,
  myAccessSourceLabel,
  API_CALL_TEMPLATE_CHANGE_TYPES,
  API_CALL_TEMPLATE_VISIBILITIES,
  API_PAGINATION_SOURCES,
  API_PAGINATION_STOP_REASONS,
  API_PAGINATION_STRATEGIES,
  API_RECURRENCE_HALT_REASONS,
  apiCallTemplateChangeLabel,
  apiCallTemplateVisibilityLabel,
  apiPaginationSourceLabel,
  apiPaginationStrategyLabel,
  apiRecurrenceHaltReasonLabel,
  apiPaginationStopReasonLabel,
  VERIFICATION_CHECK_KINDS,
  VERIFICATION_COMPARATORS,
  VERIFICATION_SAMPLE_SOURCES,
  VERIFICATION_STATUSES,
  verificationCheckKindLabel,
  verificationComparatorLabel,
  verificationSampleSourceLabel,
  verificationStatusLabel,
  aiProviderLabel,
  authProviderLabel,
  channelTypeLabel,
  DATA_CLASSIFICATIONS,
  dataClassificationLabel,
  dbTypeLabel,
  enumOptions,
  BULK_INVITE_STATUSES,
  bulkInviteStatusLabel,
  invitationStatusLabel,
  maskingStrategyLabel,
  MASKING_STRATEGIES,
  maskingDatePrecisionLabel,
  MASKING_DATE_PRECISIONS,
  DIMENSION_CAPABLE_PROVIDERS,
  EMBEDDING_PROVIDERS,
  oauth2ProviderLabel,
  queryStatusLabel,
  queryTypeLabel,
  RAG_STORE_TYPES,
  ragStoreTypeLabel,
  riskLevelLabel,
  roleLabel,
  sslModeLabel,
  VOTING_STRATEGIES,
  VOYAGE_DIMENSIONS,
  ORCHESTRATION_PROVIDERS,
  votingStrategyLabel,
  QUERY_DECISION_CAUSES,
  QUERY_DECISION_FACTORS,
  queryDecisionCauseLabel,
  queryDecisionFactorLabel,
} from '../enumLabels';
import type {
  AiProvider,
  AuthProvider,
  ChannelType,
  DbType,
  InvitationStatus,
  MaskingStrategy,
  OAuth2Provider,
  QueryStatus,
  QueryType,
  RiskLevel,
  Role,
  SslMode,
} from '@/types/api';

// Stub TFunction that just echoes the key. Lets us assert each helper builds
// the right key shape without depending on the loaded English JSON.
const stubT = ((key: string) => key) as unknown as TFunction;
const t = i18n.t.bind(i18n) as unknown as TFunction;

describe('enumLabels (key shape)', () => {
  it('queryStatusLabel builds enums.query_status.<value>', () => {
    expect(queryStatusLabel(stubT, 'PENDING_REVIEW')).toBe('enums.query_status.PENDING_REVIEW');
  });
  it('accessGrantStatusLabel builds enums.access_grant_status.<value>', () => {
    expect(accessGrantStatusLabel(stubT, 'APPROVED')).toBe('enums.access_grant_status.APPROVED');
  });
  it('resolves every call template, recurrence and pagination value (#981)', () => {
    const labels = [
      ...API_CALL_TEMPLATE_VISIBILITIES.map((v) => apiCallTemplateVisibilityLabel(t, v)),
      ...API_CALL_TEMPLATE_CHANGE_TYPES.map((v) => apiCallTemplateChangeLabel(t, v)),
      ...API_PAGINATION_STRATEGIES.map((v) => apiPaginationStrategyLabel(t, v)),
      ...API_PAGINATION_SOURCES.map((v) => apiPaginationSourceLabel(t, v)),
      ...API_RECURRENCE_HALT_REASONS.map((v) => apiRecurrenceHaltReasonLabel(t, v)),
    ];
    for (const label of labels) {
      expect(label).not.toContain('enums.');
      expect(label).not.toMatch(/^[A-Z_]{4,}$/);
    }
  });
  it('apiRecurrenceHaltReasonLabel shows an unknown code as sent', () => {
    expect(apiRecurrenceHaltReasonLabel(t, 'SOMETHING_NEW')).toBe('SOMETHING_NEW');
  });
  it('apiPaginationStopReasonLabel resolves every stop reason', () => {
    expect(apiPaginationStopReasonLabel(stubT, 'END')).toBe('enums.api_pagination_stop_reason.END');
    for (const reason of API_PAGINATION_STOP_REASONS) {
      expect(apiPaginationStopReasonLabel(t, reason)).not.toContain('enums.');
    }
  });
  it('queryTypeLabel builds enums.query_type.<value>', () => {
    expect(queryTypeLabel(stubT, 'SELECT')).toBe('enums.query_type.SELECT');
  });
  it('riskLevelLabel builds enums.risk_level.<value>', () => {
    expect(riskLevelLabel(stubT, 'HIGH')).toBe('enums.risk_level.HIGH');
  });
  it('roleLabel builds enums.role.<value>', () => {
    expect(roleLabel(stubT, 'ADMIN')).toBe('enums.role.ADMIN');
  });
  it('dbTypeLabel builds enums.db_type.<value>', () => {
    expect(dbTypeLabel(stubT, 'POSTGRESQL')).toBe('enums.db_type.POSTGRESQL');
  });
  it('sslModeLabel builds enums.ssl_mode.<value>', () => {
    expect(sslModeLabel(stubT, 'VERIFY_CA')).toBe('enums.ssl_mode.VERIFY_CA');
  });
  it('channelTypeLabel builds enums.channel_type.<value>', () => {
    expect(channelTypeLabel(stubT, 'MS_TEAMS')).toBe('enums.channel_type.MS_TEAMS');
  });
  it('aiProviderLabel builds enums.ai_provider.<value>', () => {
    expect(aiProviderLabel(stubT, 'OPENAI')).toBe('enums.ai_provider.OPENAI');
  });
  it('authProviderLabel builds enums.auth_provider.<value>', () => {
    expect(authProviderLabel(stubT, 'OAUTH2')).toBe('enums.auth_provider.OAUTH2');
  });
  it('oauth2ProviderLabel builds enums.oauth2_provider.<value>', () => {
    expect(oauth2ProviderLabel(stubT, 'GOOGLE')).toBe('enums.oauth2_provider.GOOGLE');
  });
  it('invitationStatusLabel builds enums.invitation_status.<value>', () => {
    expect(invitationStatusLabel(stubT, 'PENDING')).toBe('enums.invitation_status.PENDING');
  });
  it('maskingStrategyLabel builds enums.masking_strategy.<value>', () => {
    expect(maskingStrategyLabel(stubT, 'PARTIAL')).toBe('enums.masking_strategy.PARTIAL');
  });
  it('dataClassificationLabel builds enums.data_classification.<value>', () => {
    expect(dataClassificationLabel(stubT, 'PII')).toBe('enums.data_classification.PII');
  });
});

describe('enumLabels (English text round-trip)', () => {
  const statuses: QueryStatus[] = [
    'PENDING_AI', 'PENDING_REVIEW', 'APPROVED', 'EXECUTED',
    'REJECTED', 'TIMED_OUT', 'FAILED', 'CANCELLED',
  ];
  const types: QueryType[] = ['SELECT', 'INSERT', 'UPDATE', 'DELETE', 'DDL'];
  const risks: RiskLevel[] = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
  const roles: Role[] = ['ADMIN', 'REVIEWER', 'ANALYST', 'READONLY'];
  const dbs: DbType[] = ['POSTGRESQL', 'MYSQL', 'MARIADB', 'ORACLE', 'MSSQL', 'CUSTOM'];
  const ssl: SslMode[] = ['DISABLE', 'REQUIRE', 'VERIFY_CA', 'VERIFY_FULL'];
  const channels: ChannelType[] = ['EMAIL', 'SLACK', 'WEBHOOK', 'DISCORD', 'TELEGRAM', 'MS_TEAMS'];
  const ai: AiProvider[] = ['OPENAI', 'ANTHROPIC', 'OLLAMA', 'OPENAI_COMPATIBLE', 'HUGGING_FACE'];
  const auth: AuthProvider[] = ['LOCAL', 'SAML', 'OAUTH2', 'SCIM'];
  const oauth2: OAuth2Provider[] = ['GOOGLE', 'GITHUB', 'MICROSOFT', 'GITLAB', 'OIDC'];
  const invites: InvitationStatus[] = ['PENDING', 'ACCEPTED', 'REVOKED', 'EXPIRED'];
  const maskingStrategies: MaskingStrategy[] = [...MASKING_STRATEGIES];

  it('returns a non-empty resolved string for every QueryStatus', () => {
    for (const v of statuses) expect(queryStatusLabel(t, v)).not.toBe(`enums.query_status.${v}`);
  });
  it('returns a non-empty resolved string for every QueryType', () => {
    for (const v of types) expect(queryTypeLabel(t, v)).not.toBe(`enums.query_type.${v}`);
  });
  it('returns a non-empty resolved string for every RiskLevel', () => {
    for (const v of risks) expect(riskLevelLabel(t, v)).not.toBe(`enums.risk_level.${v}`);
  });
  it('returns a non-empty resolved string for every Role', () => {
    for (const v of roles) expect(roleLabel(t, v)).not.toBe(`enums.role.${v}`);
  });
  it('returns a non-empty resolved string for every DbType', () => {
    for (const v of dbs) expect(dbTypeLabel(t, v)).not.toBe(`enums.db_type.${v}`);
  });
  it('returns a non-empty resolved string for every SslMode', () => {
    for (const v of ssl) expect(sslModeLabel(t, v)).not.toBe(`enums.ssl_mode.${v}`);
  });
  it('returns a non-empty resolved string for every ChannelType', () => {
    for (const v of channels) expect(channelTypeLabel(t, v)).not.toBe(`enums.channel_type.${v}`);
  });
  it('returns a non-empty resolved string for every AiProvider', () => {
    for (const v of ai) expect(aiProviderLabel(t, v)).not.toBe(`enums.ai_provider.${v}`);
  });
  it('returns a non-empty resolved string for every AuthProvider', () => {
    for (const v of auth) expect(authProviderLabel(t, v)).not.toBe(`enums.auth_provider.${v}`);
  });
  it('returns a non-empty resolved string for every OAuth2Provider', () => {
    for (const v of oauth2) expect(oauth2ProviderLabel(t, v)).not.toBe(`enums.oauth2_provider.${v}`);
  });
  it('returns a translated label for every bulk invite status', () => {
    for (const v of BULK_INVITE_STATUSES)
      expect(bulkInviteStatusLabel(t, v)).not.toBe(`enums.bulk_invite_status.${v}`);
  });

  it('returns a non-empty resolved string for every InvitationStatus', () => {
    for (const v of invites) expect(invitationStatusLabel(t, v)).not.toBe(`enums.invitation_status.${v}`);
  });
  it('returns a non-empty resolved string for every MaskingStrategy', () => {
    for (const v of maskingStrategies) {
      expect(maskingStrategyLabel(t, v)).not.toBe(`enums.masking_strategy.${v}`);
    }
  });
  it('returns a non-empty resolved string for every masking date precision', () => {
    for (const v of MASKING_DATE_PRECISIONS) {
      expect(maskingDatePrecisionLabel(t, v)).not.toBe(`enums.masking_date_precision.${v}`);
    }
  });
  it('returns a non-empty resolved string for every DataClassification', () => {
    for (const v of DATA_CLASSIFICATIONS) {
      expect(dataClassificationLabel(t, v)).not.toBe(`enums.data_classification.${v}`);
    }
  });

  it('renders well-known English labels', () => {
    expect(queryStatusLabel(t, 'PENDING_REVIEW')).toBe('Pending review');
    expect(queryStatusLabel(t, 'TIMED_OUT')).toBe('Timed out');
    expect(roleLabel(t, 'READONLY')).toBe('Read-only');
    expect(dbTypeLabel(t, 'MSSQL')).toBe('Microsoft SQL Server');
    expect(channelTypeLabel(t, 'MS_TEAMS')).toBe('Microsoft Teams');
    expect(sslModeLabel(t, 'VERIFY_CA')).toBe('Verify CA');
    expect(aiProviderLabel(t, 'HUGGING_FACE')).toBe('Hugging Face');
  });
});

describe('ragStoreTypeLabel', () => {
  it('translates each RAG store type', () => {
    expect(ragStoreTypeLabel(t, 'PGVECTOR')).toBe('In-app (pgvector)');
    expect(ragStoreTypeLabel(t, 'QDRANT')).toBe('Qdrant');
  });

  it('exposes the store types and embedding providers (Anthropic excluded)', () => {
    expect(RAG_STORE_TYPES).toEqual(['PGVECTOR', 'QDRANT']);
    expect(EMBEDDING_PROVIDERS).not.toContain('ANTHROPIC');
    expect(EMBEDDING_PROVIDERS).toContain('OPENAI');
  });

  // AF-918: the two capability axes cut in opposite directions — Anthropic is chat-only, Voyage is
  // embedding-only, and each list must exclude exactly one of them.
  it('offers Voyage as an embedding provider but never as an orchestration member', () => {
    expect(EMBEDDING_PROVIDERS).toContain('VOYAGE');
    expect(ORCHESTRATION_PROVIDERS).not.toContain('VOYAGE');
  });

  it('labels Voyage by vendor name', () => {
    expect(aiProviderLabel(t, 'VOYAGE')).toBe('Voyage AI');
  });

  // Mirrors AiProviderCapabilities.supportsConfigurableDimensions: Ollama returns whatever its model
  // natively emits, so the backend rejects a requested width for it.
  it('lists only the providers that honour a requested vector length', () => {
    expect(DIMENSION_CAPABLE_PROVIDERS).toEqual([
      'OPENAI',
      'OPENAI_COMPATIBLE',
      'HUGGING_FACE',
      'VOYAGE',
    ]);
    expect(DIMENSION_CAPABLE_PROVIDERS).not.toContain('OLLAMA');
    expect(DIMENSION_CAPABLE_PROVIDERS.every((p) => EMBEDDING_PROVIDERS.includes(p))).toBe(true);
  });

  it('lists exactly the four widths Voyage can emit', () => {
    expect(VOYAGE_DIMENSIONS).toEqual([256, 512, 1024, 2048]);
  });
});

describe('votingStrategyLabel', () => {
  it('translates each voting strategy', () => {
    expect(votingStrategyLabel(t, 'WEIGHTED_AVERAGE')).toBe('Weighted average');
    expect(votingStrategyLabel(t, 'MAX_RISK')).toBe('Highest risk');
    expect(votingStrategyLabel(t, 'MAJORITY')).toBe('Majority vote');
  });

  it('exposes voting strategies and all orchestration providers (incl. Anthropic)', () => {
    expect(VOTING_STRATEGIES).toEqual(['WEIGHTED_AVERAGE', 'MAX_RISK', 'MAJORITY']);
    expect(ORCHESTRATION_PROVIDERS).toContain('ANTHROPIC');
    expect(ORCHESTRATION_PROVIDERS).toContain('OLLAMA');
  });
});

describe('enumOptions', () => {
  it('preserves order and pairs each value with its translated label', () => {
    const values = ['ADMIN', 'REVIEWER'] as const;
    const options = enumOptions(values, roleLabel, t);
    expect(options).toEqual([
      { value: 'ADMIN', label: 'Admin' },
      { value: 'REVIEWER', label: 'Reviewer' },
    ]);
  });

  it('returns an empty array for an empty input', () => {
    expect(enumOptions([] as readonly Role[], roleLabel, t)).toEqual([]);
  });
});

import {
  API_AUTH_METHODS,
  API_PROTOCOLS,
  API_DRIFT_FINDING_STATUSES,
  API_SCHEMA_TYPES,
  OAUTH2_CLIENT_AUTHS,
  OAUTH2_GRANT_TYPES,
  apiAuthMethodLabel,
  apiConnectorHealthStatusLabel,
  apiDriftFindingKindLabel,
  apiDriftFindingStatusLabel,
  apiProtocolLabel,
  apiSchemaTypeLabel,
  oauth2ClientAuthLabel,
  oauth2GrantTypeLabel,
} from '../enumLabels';

describe('API governance enum labels (AF-500)', () => {
  it('maps API protocols to their translations', () => {
    expect(apiProtocolLabel(t, 'REST')).toBe('REST');
    expect(apiProtocolLabel(t, 'GRAPHQL')).toBe('GraphQL');
    expect(API_PROTOCOLS).toContain('GRPC');
  });

  it('maps API auth methods to their translations', () => {
    expect(apiAuthMethodLabel(t, 'NONE')).toBe('None');
    expect(apiAuthMethodLabel(t, 'BEARER_TOKEN')).toBe('Bearer Token');
    expect(API_AUTH_METHODS).toContain('MTLS');
  });

  it('maps API drift kinds, finding statuses and health statuses (#896)', () => {
    expect(apiDriftFindingKindLabel(t, 'OPERATION_REMOVED')).toBe('Operation removed');
    expect(apiDriftFindingKindLabel(t, 'CLASSIFICATION_FLIPPED')).toBe('Read/write flipped');
    expect(API_DRIFT_FINDING_STATUSES).toEqual(['OPEN', 'ACCEPTED', 'DISMISSED']);
    expect(apiDriftFindingStatusLabel(t, 'DISMISSED')).toBe('Dismissed');
    expect(apiConnectorHealthStatusLabel(t, 'UNKNOWN')).toBe('Unknown');
    expect(apiConnectorHealthStatusLabel(t, 'UNHEALTHY')).toBe('Unhealthy');
  });

  it('maps API schema types to their translations', () => {
    expect(apiSchemaTypeLabel(t, 'OPENAPI')).toBe('OpenAPI');
    expect(apiSchemaTypeLabel(t, 'GRPC_PROTO')).toBe('gRPC Proto');
    expect(apiSchemaTypeLabel(t, 'POSTMAN_COLLECTION')).toBe('Postman Collection');
    expect(API_SCHEMA_TYPES).toHaveLength(5);
  });

  it('maps OAuth2 grant types to their translations', () => {
    expect(OAUTH2_GRANT_TYPES).toEqual(['CLIENT_CREDENTIALS', 'REFRESH_TOKEN', 'PASSWORD']);
    expect(oauth2GrantTypeLabel(t, 'CLIENT_CREDENTIALS')).toBe('Client Credentials');
    expect(oauth2GrantTypeLabel(t, 'REFRESH_TOKEN')).toBe('Refresh Token');
    for (const v of OAUTH2_GRANT_TYPES) {
      expect(oauth2GrantTypeLabel(t, v)).not.toBe(`enums.oauth2_grant_type.${v}`);
    }
  });

  it('maps OAuth2 client-auth methods to their translations', () => {
    expect(OAUTH2_CLIENT_AUTHS).toEqual(['CLIENT_SECRET_BASIC', 'CLIENT_SECRET_POST']);
    for (const v of OAUTH2_CLIENT_AUTHS) {
      expect(oauth2ClientAuthLabel(t, v)).not.toBe(`enums.oauth2_client_auth.${v}`);
    }
  });
});

describe('post-deployment verification enum labels (#1027)', () => {
  it('translates every verification status, check kind and comparator', () => {
    for (const v of VERIFICATION_STATUSES) {
      expect(verificationStatusLabel(t, v)).not.toBe(`enums.verification_status.${v}`);
    }
    for (const v of VERIFICATION_CHECK_KINDS) {
      expect(verificationCheckKindLabel(t, v)).not.toBe(`enums.verification_check_kind.${v}`);
    }
    for (const v of VERIFICATION_COMPARATORS) {
      expect(verificationComparatorLabel(t, v)).not.toBe(`enums.verification_comparator.${v}`);
    }
    for (const v of VERIFICATION_SAMPLE_SOURCES) {
      expect(verificationSampleSourceLabel(t, v)).not.toBe(`enums.verification_sample_source.${v}`);
    }
    expect(verificationSampleSourceLabel(t, 'PIPELINE')).toBe('Pipeline');
    expect(verificationStatusLabel(t, 'FAILED')).toBe('failed');
    expect(verificationComparatorLabel(t, 'LT')).toBe('<');
  });
});

describe('myAccessSourceLabel (#1451)', () => {
  const grant = { can_read: true, can_write: false, can_ddl: false, can_break_glass: false };

  it('names a group, a temporary grant and a direct grant', () => {
    expect(myAccessSourceLabel(t, { kind: 'GROUP', group_name: 'analysts', ...grant })).toBe(
      'Group: analysts',
    );
    expect(myAccessSourceLabel(t, { kind: 'DIRECT', access_request_id: 'r-1', ...grant })).toBe(
      'Temporary',
    );
    expect(myAccessSourceLabel(t, { kind: 'DIRECT', ...grant })).toBe('Direct');
  });

  it('calls a direct grant with an expiry direct when no access request created it', () => {
    expect(
      myAccessSourceLabel(t, { kind: 'DIRECT', expires_at: '2026-10-01T12:00:00Z', ...grant }),
    ).toBe('Direct');
  });
});

describe('decision explanation sentences (#1452)', () => {
  it('has a sentence for every cause and factor', () => {
    expect(QUERY_DECISION_CAUSES).toHaveLength(11);
    expect(QUERY_DECISION_FACTORS).toHaveLength(7);
    for (const v of QUERY_DECISION_CAUSES) {
      expect(queryDecisionCauseLabel(t, v)).toMatch(/^[A-Z].*\.$/);
    }
    for (const v of QUERY_DECISION_FACTORS) {
      expect(queryDecisionFactorLabel(t, v)).toMatch(/^[A-Z].*\.$/);
    }
  });
});
