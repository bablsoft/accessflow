export type Role = 'READONLY' | 'ANALYST' | 'REVIEWER' | 'ADMIN' | 'AUDITOR';
export type AuthProvider = 'LOCAL' | 'SAML' | 'OAUTH2' | 'SCIM';
export type OAuth2Provider =
  | 'GOOGLE'
  | 'GITHUB'
  | 'MICROSOFT'
  | 'GITLAB'
  | 'OIDC'
  | 'GITHUB_ENTERPRISE'
  | 'GITLAB_ENTERPRISE';
export type DbType =
  | 'POSTGRESQL'
  | 'MYSQL'
  | 'MARIADB'
  | 'ORACLE'
  | 'MSSQL'
  | 'CUSTOM'
  | 'MONGODB'
  | 'COUCHBASE'
  | 'REDIS'
  | 'CASSANDRA'
  | 'SCYLLADB'
  | 'ELASTICSEARCH'
  | 'OPENSEARCH'
  | 'DYNAMODB'
  | 'NEO4J'
  | 'SNOWFLAKE'
  | 'BIGQUERY'
  | 'DATABRICKS';
/**
 * Connector family. RELATIONAL is the SQL (JDBC) umbrella; WAREHOUSE is the cloud data-warehouse
 * family (SQL-dialect but engine-managed); every other value belongs to the NoSQL umbrella of
 * engine-managed (native, non-JDBC) connectors.
 */
export type ConnectorCategory =
  | 'RELATIONAL'
  | 'WAREHOUSE'
  | 'DOCUMENT'
  | 'KEY_VALUE'
  | 'WIDE_COLUMN'
  | 'SEARCH'
  | 'GRAPH';
export type SslMode = 'DISABLE' | 'REQUIRE' | 'VERIFY_CA' | 'VERIFY_FULL';

// Optional per-datasource environment (#861); null resolves to the org-wide SQL review ruleset.
export type DatasourceEnvironment = 'DEVELOPMENT' | 'TEST' | 'STAGING' | 'PRODUCTION';
/** What a bytes-scanned cap does when a query has no bytes estimate (#941). */
export type BytesCapMissingEstimateAction = 'REQUIRE_REVIEW' | 'REJECT';
/** Which configuration supplied the binding bytes-scanned cap (#941). */
export type BytesScannedCapSource = 'DATASOURCE' | 'GRANT';
/** How a query's bytes estimate compared against its cap (#941). */
export type BytesScannedCapOutcome =
  | 'WITHIN'
  | 'EXCEEDED'
  | 'NO_ESTIMATE_REVIEW'
  | 'NO_ESTIMATE_REJECTED';
export type MaskingStrategy =
  | 'FULL'
  | 'PARTIAL'
  | 'HASH'
  | 'EMAIL'
  | 'FORMAT_PRESERVING'
  | 'REGEX_REPLACE'
  | 'CONSTANT'
  | 'NULLIFY'
  | 'KEEP_FIRST'
  | 'NUMERIC_BUCKET'
  | 'DATE_GENERALIZE';
export type MaskingDatePrecision = 'YEAR' | 'QUARTER' | 'MONTH';
export type QueryStatus =
  | 'PENDING_AI'
  | 'PENDING_REVIEW'
  | 'APPROVED'
  | 'EXECUTED'
  | 'REJECTED'
  | 'TIMED_OUT'
  | 'FAILED'
  | 'CANCELLED';
export type QueryType = 'SELECT' | 'INSERT' | 'UPDATE' | 'DELETE' | 'DDL';
export type RiskLevel = 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';
export type RoutingAction =
  | 'AUTO_APPROVE'
  | 'AUTO_REJECT'
  | 'REQUIRE_APPROVALS'
  | 'ESCALATE';
export type ComparisonOperator = 'LT' | 'LTE' | 'GT' | 'GTE' | 'EQ';
/** Structural feature of a parsed SQL statement (#940). */
export type QueryShape =
  | 'JOIN'
  | 'UNION'
  | 'SUBQUERY'
  | 'CTE'
  | 'GROUP_BY'
  | 'HAVING'
  | 'AGGREGATE'
  | 'WINDOW_FUNCTION';
/** Leaf condition operands the guided routing-policy builder exposes. */
export type RoutingConditionOperand =
  | 'query_type'
  | 'referenced_table'
  | 'risk_level'
  | 'risk_score'
  | 'requester_role'
  | 'requester_group'
  | 'time_of_day'
  | 'day_of_week'
  | 'has_where'
  | 'has_limit'
  | 'query_shape'
  | 'transactional'
  | 'source_ip'
  | 'user_agent'
  | 'time_since_last_approval'
  | 'cicd_origin'
  | 'estimated_rows'
  | 'estimated_bytes_scanned'
  | 'data_budget_used_percent'
  | 'scan_type';
export type Weekday =
  | 'MONDAY'
  | 'TUESDAY'
  | 'WEDNESDAY'
  | 'THURSDAY'
  | 'FRIDAY'
  | 'SATURDAY'
  | 'SUNDAY';
export type IssueSeverity = 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';
export type ChannelType =
  | 'EMAIL'
  | 'SLACK'
  | 'WEBHOOK'
  | 'DISCORD'
  | 'TELEGRAM'
  | 'MS_TEAMS'
  | 'PAGERDUTY'
  | 'SERVICENOW'
  | 'JIRA';
// Two capability axes, not one: ANTHROPIC is chat-only (no embeddings API) and VOYAGE is its
// mirror, embedding-only. See ORCHESTRATION_PROVIDERS / EMBEDDING_PROVIDERS in utils/enumLabels.
export type AiProvider =
  | 'OPENAI'
  | 'ANTHROPIC'
  | 'OLLAMA'
  | 'OPENAI_COMPATIBLE'
  | 'HUGGING_FACE'
  | 'VOYAGE';

export type RagStoreType = 'PGVECTOR' | 'QDRANT';

export type VotingStrategy = 'WEIGHTED_AVERAGE' | 'MAX_RISK' | 'MAJORITY';

/** Person vs non-human identity (#868). Service accounts hold API keys only and never sign in. */
export type PrincipalType = 'HUMAN' | 'SERVICE_ACCOUNT';

export interface User {
  id: string;
  email: string;
  display_name: string;
  /** System role enum name, or null for a user assigned a custom role (AF-522). */
  role: Role | null;
  role_id: string | null;
  /** The role's display name — always present; equals the enum name for system roles. */
  role_name: string | null;
  auth_provider: AuthProvider;
  active: boolean;
  totp_enabled: boolean;
  last_login_at: string | null;
  preferred_language: string | null;
  created_at: string;
  /** Tells a service account from a person on the admin list (#875); absent = a person. */
  principal_type?: PrincipalType;
}

/** One row of GET /api/v1/admin/users/options: an active user, with only what a user select needs. */
export interface UserOption {
  id: string;
  email: string;
  display_name?: string | null;
  principal_type: PrincipalType;
}

export interface MeProfile {
  id: string;
  email: string;
  display_name: string;
  /** Effective role NAME — a system role or a custom role's name (AF-522). */
  role: string;
  auth_provider: AuthProvider;
  totp_enabled: boolean;
  platform_admin: boolean;
  preferred_language: string | null;
}

/** Multi-tenant organization (AF-456). Quota fields are null when unlimited. */
export interface Organization {
  id: string;
  name: string;
  slug: string;
  disabled: boolean;
  max_datasources: number | null;
  max_users: number | null;
  max_queries_per_day: number | null;
  /** Onboarding governance-domain hints (AF-898) — they only add checklist steps, never access. */
  governs_apis: boolean;
  governs_deployments: boolean;
  /** Whether the self-service Request access / Request erasure surfaces are offered — visibility only. */
  offers_access_requests: boolean;
  offers_erasure_requests: boolean;
  created_at: string;
  updated_at: string;
}

export interface OrganizationUsage {
  organization_id: string;
  datasource_count: number;
  max_datasources: number | null;
  user_count: number;
  max_users: number | null;
  queries_last_24h: number;
  max_queries_per_day: number | null;
}

export interface OrganizationPage {
  content: Organization[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

// Scheduled job monitoring (#923) — platform admin only. The backend omits null fields.
export type JobExecutionStatus = 'RUNNING' | 'SUCCESS' | 'FAILED';

export type JobCadenceType = 'FIXED_DELAY' | 'FIXED_RATE' | 'CRON' | 'ONE_TIME';

export interface JobHealth {
  last_status?: JobExecutionStatus | null;
  last_abandoned: boolean;
  last_started_at?: string | null;
  last_finished_at?: string | null;
  last_duration_ms?: number | null;
  last_error_message?: string | null;
  consecutive_failures: number;
  window_success_count: number;
  window_failure_count: number;
  window_mean_duration_ms?: number | null;
}

export interface ScheduledJob {
  job_name: string;
  declaring_class?: string | null;
  method_name?: string | null;
  module?: string | null;
  cadence_type?: JobCadenceType | null;
  cadence?: string | null;
  lock_name?: string | null;
  lock_at_most_for?: string | null;
  registered: boolean;
  health: JobHealth;
}

export interface JobRegistry {
  scheduling_enabled: boolean;
  recording_enabled: boolean;
  summary_window: string;
  jobs: ScheduledJob[];
}

export interface JobExecution {
  id: string;
  job_name: string;
  lock_name?: string | null;
  instance_id?: string | null;
  started_at: string;
  finished_at?: string | null;
  duration_ms?: number | null;
  status: JobExecutionStatus;
  error_class?: string | null;
  error_message?: string | null;
  abandoned: boolean;
}

export interface JobExecutionPage {
  content: JobExecution[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

export interface CreateOrganizationInput {
  name: string;
  slug?: string | null;
  max_datasources?: number | null;
  max_users?: number | null;
  max_queries_per_day?: number | null;
}

export interface UpdateOrganizationInput {
  name?: string | null;
  max_datasources?: number | null;
  max_users?: number | null;
  max_queries_per_day?: number | null;
  governs_apis?: boolean | null;
  governs_deployments?: boolean | null;
  offers_access_requests?: boolean | null;
  offers_erasure_requests?: boolean | null;
}

export interface UpdateProfileInput {
  display_name: string;
}

export interface ChangePasswordInput {
  current_password: string;
  new_password: string;
}

export interface TotpEnrollment {
  secret: string;
  otpauth_url: string;
  qr_data_uri: string;
}

export interface ConfirmTotpInput {
  code: string;
}

export interface TotpConfirmationResponse {
  backup_codes: string[];
}

export interface DisableTotpInput {
  current_password: string;
}

export interface LocalizationConfig {
  organization_id: string;
  available_languages: string[];
  default_language: string;
  ai_review_language: string;
}

export interface UpdateLocalizationConfigInput {
  available_languages: string[];
  default_language: string;
  ai_review_language: string;
}

export interface MeLocalization {
  available_languages: string[];
  default_language: string;
  current_language: string;
}

/** The caller's document of UI preferences (#1503): a flat map from key to an opaque JSON value. */
export interface MePreferences {
  preferences: Record<string, unknown>;
  /** Absent until the first write. */
  updated_at?: string;
}

export type OnboardingStepId = 'review_queue';
export type TourId = 'dashboard' | 'editor' | 'reviews';

/**
 * One value of that document (#1469): what a user has seen of the welcome card, the tours and the
 * release notes. Every field is absent until it is first written.
 */
export interface OnboardingState {
  welcome_dismissed?: boolean;
  steps?: OnboardingStepId[];
  tours_seen?: TourId[];
  whats_new_seen?: string;
}

export interface PublicLocalizationConfig {
  available_languages: string[];
  default_language: string;
}

export interface PageEnvelope<T> {
  content: T[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

export type UserPage = PageEnvelope<User>;

export interface CreateUserInput {
  email: string;
  password: string;
  display_name?: string | null;
  role_id: string;
}

export interface UpdateUserInput {
  role_id?: string;
  active?: boolean;
  display_name?: string | null;
  attributes?: Record<string, string>;
}

export interface UserAttributes {
  attributes: Record<string, string>;
}

/**
 * The organization's own governance-domain switches (#926), read and written by an admin holding
 * `SETUP_PROGRESS_VIEW`. Visibility only — they decide which sidebar sub-sections, review-hub tabs
 * and dashboard widgets are offered, never what anyone is allowed to do.
 */
export interface GovernanceDomainsConfig {
  governs_apis: boolean;
  governs_deployments: boolean;
  /** Whether the self-service JIT Request access surface is offered. */
  offers_access_requests: boolean;
  /** Whether the self-service Request erasure surface is offered. */
  offers_erasure_requests: boolean;
}

export interface SetupProgress {
  datasources_configured: boolean;
  review_plans_configured: boolean;
  ai_provider_configured: boolean;
  /** Governance-domain hints chosen in the first-run wizard (AF-898) — they decide which of the
   *  two optional steps the checklist renders, never what the org is allowed to use. */
  governs_apis: boolean;
  api_connectors_configured: boolean;
  governs_deployments: boolean;
  deployment_pipelines_configured: boolean;
  completed_steps: number;
  total_steps: number;
  complete: boolean;
}

// ── Configuration checkup (#1462) ───────────────────────────────────────────

export type ConfigurationSeverity = 'CRITICAL' | 'WARNING' | 'INFO';

export type ConfigurationArea =
  | 'SYSTEM'
  | 'DATASOURCES'
  | 'CONNECTORS'
  | 'REVIEW_PLANS'
  | 'AI_CONFIGS'
  | 'NOTIFICATION_CHANNELS'
  | 'AUDIT_SINKS'
  | 'SAML'
  | 'SCIM';

export type ConfigurationCheckCode =
  | 'ENCRYPTION_KEY_DEMO'
  | 'JWT_KEY_DEMO'
  | 'DATASOURCE_FOREIGN_REVIEW_PLAN'
  | 'REVIEW_PLAN_NO_APPROVER_RULES'
  | 'REVIEW_STAGE_APPROVER_SHORTFALL'
  | 'DATASOURCE_ENGINE_UNAVAILABLE'
  | 'SAML_ACTIVE_WITHOUT_CERTIFICATE'
  | 'SAML_IDP_CERTIFICATE_EXPIRED'
  | 'SAML_SP_CERTIFICATE_EXPIRED'
  | 'DATASOURCE_NO_REVIEW_PLAN'
  | 'REVIEW_STAGE_SELF_APPROVAL_GAP'
  | 'REVIEW_STAGE_SERVICE_ACCOUNTS_ONLY'
  | 'DATASOURCE_HIGH_ERROR_RATE'
  | 'DATASOURCE_REPLICA_DOWN'
  | 'NOTIFICATION_NO_ACTIVE_CHANNEL'
  | 'NOTIFICATION_DELIVERY_FAILING'
  | 'AUDIT_SINK_FAILING'
  | 'SAML_IDP_CERTIFICATE_EXPIRING'
  | 'SAML_SP_CERTIFICATE_EXPIRING'
  | 'SCIM_ENABLED_WITHOUT_TOKEN'
  | 'AI_CONFIG_UNUSABLE'
  | 'AI_ANALYSIS_FAILING'
  | 'UPDATE_AVAILABLE';

/** `ERROR`: the check itself could not be evaluated, so nothing is known about its subject. */
export type ConfigurationCheckStatus = 'PASSED' | 'FAILED' | 'ERROR';

export interface ConfigurationFinding {
  /** Absent when the finding is about the whole installation rather than one object. */
  subject_id?: string;
  subject_name?: string;
  args: Record<string, string>;
}

export interface ConfigurationCheckResult {
  code: ConfigurationCheckCode;
  area: ConfigurationArea;
  severity: ConfigurationSeverity;
  status: ConfigurationCheckStatus;
  /** The true total; `findings` may be a capped prefix of it. */
  finding_count: number;
  findings: ConfigurationFinding[];
}

export interface ConfigurationCheckup {
  evaluated_at: string;
  summary: { critical: number; warning: number; info: number };
  /** An area is absent when no contributor could report on it. */
  areas: { area: ConfigurationArea; configured: boolean }[];
  checks: ConfigurationCheckResult[];
}

// ── Governance presets (#1433) ────────────────────────────────────────────────
// The backend leaves out every field without a value, so those are optional here, never null.

export type GovernancePresetKey = 'SMALL_TEAM' | 'REGULATED' | 'DEV_ONLY';
export type GovernancePresetItemKind = 'REVIEW_PLAN' | 'ROUTING_POLICY' | 'SQL_REVIEW_RULESET';
/** The preview answers `WILL_CREATE`, an apply answers `CREATED`; both can answer `SKIPPED`. */
export type GovernancePresetItemStatus = 'WILL_CREATE' | 'CREATED' | 'SKIPPED';
export type GovernancePresetSkipReason = 'NAME_EXISTS' | 'DEFAULT_RULESET_EXISTS';

export interface GovernancePresetReviewPlan {
  requires_ai_review: boolean;
  requires_human_approval: boolean;
  /** Applies to each stage. */
  min_approvals_required: number;
  approval_timeout_hours: number;
  escalation_after_hours?: number;
  nudge_interval_hours?: number;
  auto_approve_reads: boolean;
  approvers: { role: string; stage: number }[];
}

export interface GovernancePresetRoutingPolicy {
  action: RoutingAction;
  reason: string;
}

export interface GovernancePresetSqlReviewRuleset {
  rules: { rule_id: string; severity: SqlReviewSeverity }[];
}

/** Exactly one of the three detail objects is present, matching `kind`. */
export interface GovernancePresetItem {
  item_key: string;
  kind: GovernancePresetItemKind;
  /** The name the object gets — fixed English data, shown verbatim. */
  name: string;
  status: GovernancePresetItemStatus;
  skip_reason?: GovernancePresetSkipReason;
  existing_id?: string;
  review_plan?: GovernancePresetReviewPlan;
  routing_policy?: GovernancePresetRoutingPolicy;
  sql_review_ruleset?: GovernancePresetSqlReviewRuleset;
}

export interface GovernancePreset {
  key: GovernancePresetKey;
  items: GovernancePresetItem[];
}

export interface GovernancePresetList {
  has_datasources: boolean;
  presets: GovernancePreset[];
}

export interface GovernancePresetApplyItem {
  item_key: string;
  kind: GovernancePresetItemKind;
  name: string;
  status: GovernancePresetItemStatus;
  skip_reason?: GovernancePresetSkipReason;
  /** The created object, or the existing one that caused the skip. */
  id: string;
}

export interface GovernancePresetApplyResult {
  key: GovernancePresetKey;
  items: GovernancePresetApplyItem[];
}

export interface AiConfig {
  id: string;
  organization_id: string;
  name: string;
  provider: AiProvider;
  model: string;
  endpoint: string | null;
  api_key: string | null;
  timeout_ms: number;
  max_prompt_tokens: number;
  max_completion_tokens: number;
  system_prompt_template: string | null;
  langfuse_prompt_name: string | null;
  langfuse_prompt_label: string | null;
  rag_enabled: boolean;
  rag_store_type: RagStoreType | null;
  rag_top_k: number;
  rag_similarity_threshold: number;
  rag_endpoint: string | null;
  rag_collection: string | null;
  rag_api_key: string | null;
  embedding_provider: AiProvider | null;
  embedding_model: string | null;
  embedding_endpoint: string | null;
  embedding_api_key: string | null;
  // Requested vector length; null = the provider's default (AF-918).
  embedding_dimensions: number | null;
  orchestration_enabled: boolean;
  voting_strategy: VotingStrategy;
  voting_weight: number;
  guardrail_patterns: string[];
  models: AiConfigModel[];
  // AF-458 fallback pool: null/absent = not a fallback; lower value = tried first.
  fallback_priority?: number | null;
  in_use_count: number;
  created_at: string;
  updated_at: string;
}

export interface AiConfigModel {
  id?: string;
  provider: AiProvider;
  model: string;
  endpoint?: string | null;
  api_key?: string | null;
  weight: number;
  enabled: boolean;
}

export interface CreateAiConfigInput {
  name: string;
  provider: AiProvider;
  model: string;
  endpoint?: string | null;
  api_key?: string | null;
  timeout_ms?: number;
  max_prompt_tokens?: number;
  max_completion_tokens?: number;
  system_prompt_template?: string | null;
  langfuse_prompt_name?: string | null;
  langfuse_prompt_label?: string | null;
  rag_enabled?: boolean;
  rag_store_type?: RagStoreType | null;
  rag_top_k?: number;
  rag_similarity_threshold?: number;
  rag_endpoint?: string | null;
  rag_collection?: string | null;
  rag_api_key?: string | null;
  embedding_provider?: AiProvider | null;
  embedding_model?: string | null;
  embedding_endpoint?: string | null;
  embedding_api_key?: string | null;
  embedding_dimensions?: number | null;
  orchestration_enabled?: boolean;
  voting_strategy?: VotingStrategy;
  voting_weight?: number;
  guardrail_patterns?: string[];
  models?: AiConfigModel[];
  fallback_priority?: number | null;
}

export interface UpdateAiConfigInput {
  name?: string;
  provider?: AiProvider;
  model?: string;
  endpoint?: string | null;
  api_key?: string | null;
  timeout_ms?: number;
  max_prompt_tokens?: number;
  max_completion_tokens?: number;
  system_prompt_template?: string | null;
  langfuse_prompt_name?: string | null;
  langfuse_prompt_label?: string | null;
  rag_enabled?: boolean;
  rag_store_type?: RagStoreType | null;
  rag_top_k?: number;
  rag_similarity_threshold?: number;
  rag_endpoint?: string | null;
  rag_collection?: string | null;
  rag_api_key?: string | null;
  embedding_provider?: AiProvider | null;
  embedding_model?: string | null;
  embedding_endpoint?: string | null;
  embedding_api_key?: string | null;
  embedding_dimensions?: number | null;
  orchestration_enabled?: boolean;
  voting_strategy?: VotingStrategy;
  voting_weight?: number;
  guardrail_patterns?: string[];
  models?: AiConfigModel[];
  // undefined = leave unchanged; -1 clears the stored priority (stops being a fallback).
  fallback_priority?: number | null;
}

export interface TestAiConfigResult {
  status: 'OK' | 'ERROR';
  detail: string;
}

export interface RagTestResult {
  status: 'OK' | 'ERROR';
  detail: string;
  embedding_dimensions: number | null;
}

export interface RagCapabilities {
  pgvector_available: boolean;
}

export interface DefaultAiPromptResult {
  template: string;
}

export interface AiConfigInUseError {
  error: 'AI_CONFIG_IN_USE';
  boundDatasources: Array<{ id: string; name: string }>;
}

export interface KnowledgeDocument {
  id: string;
  ai_config_id: string;
  title: string;
  char_count: number;
  chunk_count: number;
  status: string;
  error_message: string | null;
  created_at: string;
  updated_at: string;
}

export interface CreateKnowledgeDocumentInput {
  title: string;
  content: string;
}

export interface SamlConfig {
  id: string | null;
  organization_id: string;
  idp_metadata_url: string | null;
  idp_entity_id: string | null;
  sp_entity_id: string | null;
  acs_url: string | null;
  slo_url: string | null;
  signing_cert_pem: string | null;
  attr_email: string;
  attr_display_name: string;
  attr_role: string | null;
  attr_groups: string | null;
  group_mappings: Record<string, string>;
  default_role: Role;
  active: boolean;
  created_at: string;
  updated_at: string;
}

export interface UpdateSamlConfigInput {
  idp_metadata_url?: string | null;
  idp_entity_id?: string | null;
  sp_entity_id?: string | null;
  acs_url?: string | null;
  slo_url?: string | null;
  signing_cert_pem?: string | null;
  attr_email?: string;
  attr_display_name?: string;
  attr_role?: string | null;
  attr_groups?: string | null;
  group_mappings?: Record<string, string> | null;
  default_role?: Role;
  active?: boolean;
}

export type ScimAttrEmail = 'userName' | 'emails.primary';
export type ScimAttrDisplayName = 'displayName' | 'name.formatted' | 'userName';

export interface ScimConfig {
  id: string | null;
  organization_id: string;
  enabled: boolean;
  attr_email: ScimAttrEmail;
  attr_display_name: ScimAttrDisplayName;
  default_role: Role;
  created_at: string | null;
  updated_at: string | null;
}

export interface UpdateScimConfigInput {
  enabled?: boolean;
  attr_email?: ScimAttrEmail;
  attr_display_name?: ScimAttrDisplayName;
  default_role?: Role;
}

export interface ScimToken {
  id: string;
  name: string;
  token_prefix: string;
  created_at: string;
  last_used_at: string | null;
  revoked_at: string | null;
}

export interface CreateScimTokenInput {
  name: string;
}

export interface CreatedScimToken {
  token: ScimToken;
  raw_token: string;
}

export interface LangfuseConfig {
  id: string | null;
  organization_id: string;
  enabled: boolean;
  host: string | null;
  public_key: string | null;
  secret_key: string | null;
  tracing_enabled: boolean;
  prompt_management_enabled: boolean;
  created_at: string;
  updated_at: string;
}

export interface UpdateLangfuseConfigInput {
  enabled?: boolean;
  host?: string | null;
  public_key?: string | null;
  secret_key?: string | null;
  tracing_enabled?: boolean;
  prompt_management_enabled?: boolean;
}

export interface LangfuseConfigTestResult {
  status: 'OK' | 'ERROR';
  message: string;
}

export interface SlackAppConfig {
  id: string;
  organization_id: string;
  app_id: string;
  default_channel_id: string;
  active: boolean;
  has_bot_token: boolean;
  has_signing_secret: boolean;
  created_at: string;
  updated_at: string;
}

export interface UpsertSlackAppConfigInput {
  app_id: string;
  default_channel_id: string;
  bot_token?: string;
  signing_secret?: string;
  active?: boolean;
}

export interface TestSlackResult {
  status: 'OK' | 'ERROR';
  detail: string;
}

export interface SlackLinkCode {
  code: string;
  expires_at: string;
}

export interface SlackLinkStatus {
  linked: boolean;
  slack_user_id: string | null;
}

// ── Personal notification preferences (#1481) ────────────────────────────────

export type NotificationCategory =
  | 'REVIEW_REQUESTS'
  | 'REVIEW_REMINDERS'
  | 'MY_REQUESTS'
  | 'ACCESS_AND_LIMITS'
  | 'OPERATIONAL_ALERTS'
  | 'SECURITY_ALERTS';

export type NotificationEmailMode = 'IMMEDIATE' | 'DAILY_DIGEST' | 'OFF';

/** What the user may choose for one category. */
export interface NotificationCategoryChoice {
  in_app: boolean;
  email_mode: NotificationEmailMode;
  push: boolean;
  slack_dm: boolean;
}

export interface NotificationCategoryPreference extends NotificationCategoryChoice {
  category: NotificationCategory;
  locked: boolean;
  digestible: boolean;
  push_supported: boolean;
}

/** Local times, `HH:mm`. The window may pass midnight. */
export interface NotificationQuietHours {
  start: string;
  end: string;
}

export interface NotificationPreferences {
  /** Left out when not set, which means UTC. */
  timezone?: string | null;
  /** Left out when not set. */
  quiet_hours?: NotificationQuietHours | null;
  digest_hour: number;
  version: number;
  slack_dm_available: boolean;
  categories: NotificationCategoryPreference[];
}

export interface UpdateNotificationPreferencesInput {
  timezone: string | null;
  quiet_hours: NotificationQuietHours | null;
  digest_hour: number;
  version: number;
  categories: ({ category: NotificationCategory } & NotificationCategoryChoice)[];
}

export interface OAuth2Config {
  id: string | null;
  organization_id: string;
  provider: OAuth2Provider;
  client_id: string | null;
  client_secret: string | null;
  scopes_override: string | null;
  tenant_id: string | null;
  display_name: string | null;
  authorization_uri: string | null;
  token_uri: string | null;
  user_info_uri: string | null;
  jwk_set_uri: string | null;
  issuer_uri: string | null;
  user_name_attribute: string | null;
  email_attribute: string | null;
  email_verified_attribute: string | null;
  display_name_attribute: string | null;
  groups_attribute: string | null;
  base_url: string | null;
  allowed_organizations: string[] | null;
  allowed_email_domains: string[] | null;
  group_mappings: Record<string, string>;
  default_role: Role;
  active: boolean;
  created_at: string;
  updated_at: string;
}

export interface UpdateOAuth2ConfigInput {
  client_id?: string | null;
  client_secret?: string | null;
  scopes_override?: string | null;
  tenant_id?: string | null;
  display_name?: string | null;
  authorization_uri?: string | null;
  token_uri?: string | null;
  user_info_uri?: string | null;
  jwk_set_uri?: string | null;
  issuer_uri?: string | null;
  user_name_attribute?: string | null;
  email_attribute?: string | null;
  email_verified_attribute?: string | null;
  display_name_attribute?: string | null;
  groups_attribute?: string | null;
  base_url?: string | null;
  allowed_organizations?: string[] | null;
  allowed_email_domains?: string[] | null;
  group_mappings?: Record<string, string> | null;
  default_role: Role;
  active: boolean;
}

export interface OAuth2ProviderSummary {
  provider: OAuth2Provider;
  display_name: string;
}

export interface Datasource {
  id: string;
  organization_id: string;
  name: string;
  db_type: DbType;
  host: string | null;
  port: number | null;
  database_name: string | null;
  username: string;
  ssl_mode: SslMode;
  connection_pool_size: number;
  max_rows_per_query: number;
  review_plan_id: string | null;
  ai_analysis_enabled: boolean;
  ai_config_id: string | null;
  text_to_sql_enabled: boolean;
  custom_driver_id: string | null;
  connector_id: string | null;
  // Connection URLs are returned only to DATASOURCE_MANAGE holders, with any embedded credential
  // masked as `<redacted>`; everyone else gets no override and an empty replica list (#1520).
  jdbc_url_override?: string | null;
  read_replicas: ReadReplica[];
  local_datacenter: string | null;
  active: boolean;
  created_at: string;
  result_cache_enabled: boolean;
  result_cache_ttl_seconds: number | null;
  // Omitted by the API when unset (null values are not serialised).
  environment?: DatasourceEnvironment | null;
  /** Pre-flight bytes-scanned cap (#941); omitted when unset. Warehouse engines only. */
  max_bytes_scanned_per_query?: number | null;
  bytes_cap_missing_estimate?: BytesCapMissingEstimateAction;
}

// One read-replica endpoint of a datasource (AF-457); the password never round-trips.
export interface ReadReplica {
  id: string;
  jdbc_url: string;
  username: string | null;
}

// Replica endpoint in a create/update payload. `id` targets an existing endpoint on update
// (absent = create new). Password semantics on update: undefined keeps the stored secret,
// empty string clears it (primary-credential fallback), non-blank re-encrypts.
export interface ReadReplicaInput {
  id?: string | null;
  jdbc_url: string;
  username?: string | null;
  password?: string | null;
}

export interface ConnectionTestResult {
  ok: boolean;
  latency_ms: number;
  message: string | null;
}

/** The classified cause on a 422 `DATASOURCE_CONNECTION_TEST_FAILED` (#1440). */
export type ConnectionFailureReason =
  | 'SSL'
  | 'AUTHENTICATION'
  | 'HOST_NOT_FOUND'
  | 'HOST_UNREACHABLE'
  | 'TIMEOUT'
  | 'DATABASE_NOT_FOUND'
  | 'UNKNOWN';

/** A failed connection test, ready to render: see `connectionTestFailure` in `utils/apiErrors`. */
export interface ConnectionTestFailure {
  /**
   * `DRIVER`: a connector's JDBC driver or engine plugin cannot be loaded. `UPLOADED_DRIVER`: the
   * same for a JDBC driver an admin uploaded. `OTHER`: not a classified failure.
   */
  kind: 'CONNECTION' | 'DRIVER' | 'UPLOADED_DRIVER' | 'OTHER';
  /** Set only for `CONNECTION`. */
  reason: ConnectionFailureReason | null;
  detail: string;
  traceId: string | null;
}

export interface CreateDatasourceInput {
  name: string;
  db_type: DbType;
  host?: string | null;
  port?: number | null;
  database_name?: string | null;
  username: string;
  password: string;
  ssl_mode: SslMode;
  connection_pool_size?: number;
  max_rows_per_query?: number;
  review_plan_id?: string | null;
  ai_analysis_enabled?: boolean;
  ai_config_id?: string | null;
  text_to_sql_enabled?: boolean;
  custom_driver_id?: string | null;
  connector_id?: string | null;
  jdbc_url_override?: string | null;
  read_replicas?: ReadReplicaInput[] | null;
  local_datacenter?: string | null;
  api_key?: string | null;
  // Snowflake only: passphrase for an encrypted PKCS#8 private key. Write-only, never returned.
  private_key_passphrase?: string | null;
  result_cache_enabled?: boolean;
  result_cache_ttl_seconds?: number | null;
  environment?: DatasourceEnvironment | null;
  max_bytes_scanned_per_query?: number | null;
  bytes_cap_missing_estimate?: BytesCapMissingEstimateAction;
}

export interface UpdateDatasourceInput {
  name?: string;
  host?: string;
  port?: number;
  database_name?: string;
  username?: string;
  password?: string;
  ssl_mode?: SslMode;
  connection_pool_size?: number;
  max_rows_per_query?: number;
  review_plan_id?: string | null;
  ai_analysis_enabled?: boolean;
  ai_config_id?: string | null;
  text_to_sql_enabled?: boolean;
  clear_ai_config?: boolean;
  jdbc_url_override?: string | null;
  // Full-list replacement merged by endpoint id; undefined keeps the current endpoints,
  // an empty array deletes them all (AF-457).
  read_replicas?: ReadReplicaInput[] | null;
  local_datacenter?: string | null;
  api_key?: string | null;
  // Snowflake only: passphrase for an encrypted PKCS#8 private key. Blank clears it.
  private_key_passphrase?: string | null;
  active?: boolean;
  result_cache_enabled?: boolean;
  result_cache_ttl_seconds?: number | null;
  // Omitted or null leaves the environment unchanged; clear_environment unsets it (#861).
  environment?: DatasourceEnvironment | null;
  clear_environment?: boolean;
  /** #941: null/undefined leaves the cap unchanged; clear_max_bytes_scanned_per_query removes it. */
  max_bytes_scanned_per_query?: number | null;
  clear_max_bytes_scanned_per_query?: boolean;
  bytes_cap_missing_estimate?: BytesCapMissingEstimateAction;
}

export interface CreatePermissionInput {
  user_id: string;
  can_read?: boolean;
  can_write?: boolean;
  can_ddl?: boolean;
  can_break_glass?: boolean;
  row_limit_override?: number | null;
  bytes_scanned_limit_override?: number | null;
  allowed_schemas?: string[] | null;
  allowed_tables?: string[] | null;
  restricted_columns?: string[] | null;
  denied_columns?: string[] | null;
  denied_schemas?: string[] | null;
  denied_tables?: string[] | null;
  denied_shapes?: QueryShape[] | null;
  expires_at?: string | null;
}

export interface CreateGroupPermissionInput {
  group_id: string;
  can_read?: boolean;
  can_write?: boolean;
  can_ddl?: boolean;
  can_break_glass?: boolean;
  row_limit_override?: number | null;
  bytes_scanned_limit_override?: number | null;
  allowed_schemas?: string[] | null;
  allowed_tables?: string[] | null;
  restricted_columns?: string[] | null;
  denied_columns?: string[] | null;
  denied_schemas?: string[] | null;
  denied_tables?: string[] | null;
  denied_shapes?: QueryShape[] | null;
  expires_at?: string | null;
}

export type DriverStatus = 'READY' | 'AVAILABLE' | 'UNAVAILABLE';

export type DriverSource = 'bundled' | 'uploaded' | 'connector';

export interface DatasourceTypeOption {
  code: DbType;
  category: ConnectorCategory;
  display_name: string;
  icon_url: string;
  default_port: number;
  default_ssl_mode: SslMode;
  jdbc_url_template: string;
  driver_status: DriverStatus;
  bundled: boolean;
  source: DriverSource;
  custom_driver_id: string | null;
  vendor_name: string | null;
  driver_class: string | null;
  connector_id: string | null;
  description: string | null;
  documentation_url: string | null;
}

export interface DatasourceTypesResponse {
  types: DatasourceTypeOption[];
}

/** External secret-store providers enabled in this deployment (AF-448). */
export interface SecretProvidersResponse {
  providers: SecretProvider[];
}

export type SecretProvider = 'vault' | 'aws' | 'azure';

export interface Connector {
  id: string;
  db_type: DbType;
  category: ConnectorCategory;
  name: string;
  icon_url: string;
  vendor: string | null;
  description: string | null;
  documentation_url: string | null;
  default_port: number;
  default_ssl_mode: SslMode;
  jdbc_url_template: string;
  driver_class: string | null;
  driver_status: DriverStatus;
  bundled: boolean;
}

export interface ConnectorListResponse {
  connectors: Connector[];
}

export interface CustomDriver {
  id: string;
  organization_id: string;
  vendor_name: string;
  target_db_type: DbType;
  driver_class: string;
  jar_filename: string;
  jar_sha256: string;
  jar_size_bytes: number;
  uploaded_by_user_id: string;
  uploaded_by_display_name: string;
  created_at: string;
}

export interface CustomDriverListResponse {
  drivers: CustomDriver[];
}

export interface CustomDriverUploadInput {
  jar: File;
  vendor_name: string;
  target_db_type: DbType;
  driver_class: string;
  expected_sha256: string;
}

export type DatasourcePage = PaginatedResponse<Datasource>;

/**
 * Server-aligned review plan shape returned by `GET /api/v1/review-plans` and friends.
 * Field names match the backend snake_case JSON contract.
 */
export interface ReviewPlanApprover {
  user_id: string | null;
  /** Role NAME — a system role or a custom role's name (AF-522). */
  role: string | null;
  stage: number;
}

export interface ReviewPlan {
  id: string;
  organization_id: string;
  name: string;
  description: string | null;
  requires_ai_review: boolean;
  requires_human_approval: boolean;
  min_approvals_required: number;
  approval_timeout_hours: number;
  /** Hours before an idle request is escalated (#622); null disables escalation. */
  escalation_after_hours: number | null;
  /** Hours between reminders to undecided reviewers; null disables nudges. */
  nudge_interval_hours: number | null;
  auto_approve_reads: boolean;
  notify_channels: string[];
  approvers: ReviewPlanApprover[];
  created_at: string;
}

export interface ReviewPlanWriteRequest {
  name?: string;
  description?: string | null;
  requires_ai_review?: boolean;
  requires_human_approval?: boolean;
  min_approvals_required?: number;
  approval_timeout_hours?: number;
  escalation_after_hours?: number | null;
  nudge_interval_hours?: number | null;
  auto_approve_reads?: boolean;
  notify_channels?: string[];
  approvers?: ReviewPlanApprover[];
}

export interface ReviewPlanTemplateApprover {
  role: string;
  stage: number;
}

export interface ReviewPlanTemplateDefaults {
  requires_ai_review: boolean;
  requires_human_approval: boolean;
  min_approvals_required: number;
  approval_timeout_hours: number;
  auto_approve_reads: boolean;
  approvers: ReviewPlanTemplateApprover[];
}

/** Active service accounts holding a role, by role name (#1131). */
export interface ApproverRoleServiceAccountCount {
  role_name: string;
  service_account_count: number;
}

export interface ReviewPlanTemplate {
  key: string;
  name: string;
  description: string;
  defaults: ReviewPlanTemplateDefaults;
}

export interface PendingReviewItem {
  id: string;
  datasource: { id: string; name: string };
  submitted_by: { id: string; email: string };
  /** The human an API-key submitter acted for (#874); null for a human submission. */
  on_behalf_of_user_id?: string | null;
  sql_text: string;
  query_type: QueryType;
  justification: string;
  ai_analysis: {
    id: string;
    risk_level: RiskLevel;
    risk_score: number;
    summary: string;
  } | null;
  /** Advisory approval-outcome prediction in [0,1] (AF-645); absent when unscored or a sentinel. */
  approval_probability?: number | null;
  /**
   * The delegator whose out-of-office delegation made this row visible (#622), or null when the
   * reviewer is eligible in their own right — even if a delegation would also have covered it.
   */
  delegated_for?: { id: string } | null;
  /**
   * How many SQL review findings fired at BLOCK for this row (#864) — why it could not
   * auto-approve. Always present on the wire; optional so fixtures stay valid.
   */
  sql_review_blocking_count?: number;
  current_stage: number;
  /**
   * Approvals collected at the current stage and who gave them (#1363). Omitted when the
   * datasource's plan has no approver rules.
   */
  review_progress?: PendingReviewProgress | null;
  created_at: string;
}

/** A reviewer who approved a queued query; `on_behalf_of` names the delegator of a delegated approval. */
export interface QueueApprover extends ReviewerRef {
  on_behalf_of?: ReviewerRef | null;
}

/** Approval progress of one review-queue row at its current stage (#1363). Display data only. */
export interface PendingReviewProgress {
  current_stage: number;
  /** 1-based position of the current stage among the plan's stages — stage numbers may have gaps. */
  stage_position: number;
  total_stages: number;
  required_approvals: number;
  approvals_granted: number;
  approvers: QueueApprover[];
}

export interface PendingReviewsPage {
  content: PendingReviewItem[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

export type ReviewDecisionType = 'APPROVED' | 'REJECTED' | 'REQUESTED_CHANGES';

export interface ReviewDecisionResult {
  query_request_id: string;
  decision_id: string;
  decision: ReviewDecisionType;
  resulting_status: QueryStatus;
  idempotent_replay: boolean;
}

export type BulkReviewRowStatus = 'SUCCESS' | 'FORBIDDEN' | 'INVALID_STATE' | 'NOT_FOUND';

export interface BulkReviewRowResult {
  query_request_id: string;
  status: BulkReviewRowStatus;
  decision?: ReviewDecisionType;
  resulting_status?: QueryStatus;
  decision_id?: string;
  idempotent_replay?: boolean;
  error?: string;
  error_code?: string;
}

export interface BulkReviewDecisionResponse {
  results: BulkReviewRowResult[];
}

// --- Access requests (JIT time-bound access) ---

export type AccessGrantStatus =
  | 'PENDING'
  | 'APPROVED'
  | 'REJECTED'
  | 'EXPIRED'
  | 'REVOKED'
  | 'CANCELLED';

export type AccessResourceKind = 'DATASOURCE' | 'API_CONNECTOR';

export interface AccessRequest {
  id: string;
  resource_kind: AccessResourceKind;
  datasource_id: string | null;
  datasource_name: string | null;
  connector_id: string | null;
  connector_name: string | null;
  requester_id: string;
  requester_email: string | null;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  allowed_schemas: string[] | null;
  allowed_tables: string[] | null;
  allowed_operations: string[] | null;
  requested_duration: string;
  justification: string;
  pre_approve_queries: boolean;
  status: AccessGrantStatus;
  expires_at: string | null;
  granted_permission_id: string | null;
  created_at: string;
  updated_at: string;
}

export type AccessRequestPage = PageEnvelope<AccessRequest>;

export interface SubmitAccessRequestInput {
  datasource_id?: string | null;
  connector_id?: string | null;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  allowed_schemas?: string[] | null;
  allowed_tables?: string[] | null;
  allowed_operations?: string[] | null;
  requested_duration: string;
  justification: string;
  pre_approve_queries?: boolean;
}

export interface RequestableDatasource {
  id: string;
  name: string;
}

export interface RequestableConnector {
  id: string;
  name: string;
  protocol: string;
}

export interface RequestableConnectorOperation {
  operation_id: string;
  verb: string;
  path: string;
  summary: string | null;
  write: boolean;
}

export interface RequestableSchemaNamespace {
  name: string;
  tables: string[];
}

export interface RequestableDatasourceSchema {
  schemas: RequestableSchemaNamespace[];
}

// --- The caller's own access (#1448). Fields without a value are omitted, never null. ---

export type MyAccessSourceKind = 'DIRECT' | 'GROUP';

export interface MyAccessSource {
  kind: MyAccessSourceKind;
  group_name?: string;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  can_break_glass: boolean;
  expires_at?: string;
  access_request_id?: string;
}

/** A value and the positions in `sources` of the grants it comes from. */
export interface MyAccessEntry {
  value: string;
  source_indexes: number[];
}

/** One allow-list; `unrestricted` means only that this list is empty. */
export interface MyAccessScope {
  unrestricted: boolean;
  entries: MyAccessEntry[];
}

export interface MyDatasourceAccess {
  datasource_id: string;
  name: string;
  db_type: DbType;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  can_break_glass: boolean;
  expires_at?: string;
  /** False when a direct grant without expiry would make approving an access request fail. */
  jit_requestable: boolean;
  sources: MyAccessSource[];
}

export interface MyAccessOverview {
  /** The caller's role skips the per-datasource grant check, so the grants listed are not consulted. */
  query_admin: boolean;
  datasources: MyDatasourceAccess[];
}

export interface MyDatasourceAccessDetail extends MyDatasourceAccess {
  allowed_schemas: MyAccessScope;
  allowed_tables: MyAccessScope;
  denied_schemas: MyAccessEntry[];
  denied_tables: MyAccessEntry[];
  denied_columns: MyAccessEntry[];
  restricted_columns: MyAccessEntry[];
  denied_shapes: MyAccessEntry[];
  row_cap?: { value: number; source_indexes: number[] };
  bytes_scanned_limit?: { value: number; source_indexes: number[] };
  table_row_limits: { schema?: string; table: string; max_rows: number }[];
  masked_columns: string[];
  row_filtered_tables: string[];
}

// --- Permission refusal on query submission: 403 DATASOURCE_ACCESS_DENIED (#1447) ---

export type DatasourceAccessDenialReason =
  | 'NO_ACTIVE_GRANT'
  | 'GRANT_EXPIRED'
  | 'MISSING_CAPABILITY'
  | 'TABLE_NOT_ALLOWED'
  | 'TABLE_DENIED'
  | 'COLUMN_DENIED'
  | 'SHAPE_DENIED';

export type DatasourceAccessCapability = 'READ' | 'WRITE' | 'DDL';

export interface DatasourceAccessDenial {
  error: 'DATASOURCE_ACCESS_DENIED';
  detail?: string;
  /** Absent when the server sent none, or one this client does not know. */
  reason?: DatasourceAccessDenialReason;
  datasource_id: string;
  capability: DatasourceAccessCapability;
  objects: string[];
  /** True only when an approved access request could cure the refusal — decided by the server. */
  requestable: boolean;
}

export interface PendingAccessRequestItem {
  id: string;
  resource_kind: AccessResourceKind;
  datasource: { id: string; name: string | null } | null;
  connector: { id: string; name: string | null } | null;
  requested_by: { id: string; email: string | null };
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  allowed_schemas: string[] | null;
  allowed_tables: string[] | null;
  allowed_operations: string[] | null;
  requested_duration: string;
  justification: string;
  pre_approve_queries: boolean;
  current_stage: number;
  created_at: string;
}

export type PendingAccessRequestsPage = PageEnvelope<PendingAccessRequestItem>;

export interface AccessDecisionResult {
  access_request_id: string;
  decision_id: string | null;
  decision: ReviewDecisionType;
  resulting_status: AccessGrantStatus;
  idempotent_replay: boolean;
}

export type AccessPermissionOutcome =
  | 'REMOVED'
  | 'ALREADY_GONE'
  | 'KEPT_FOR_ANOTHER_REQUEST'
  | 'KEPT_AS_ADMIN_GRANT';

export interface AccessRevocationResult {
  access_request_id: string;
  resulting_status: AccessGrantStatus;
  no_op: boolean;
  /** The requester still has direct access to the resource; `permission_outcome` says why. */
  permission_retained: boolean;
  permission_outcome: AccessPermissionOutcome;
}

export interface AiIssue {
  severity: IssueSeverity;
  category: string;
  message: string;
  suggestion: string;
  line?: number;
}

export type OptimizationType = 'INDEX' | 'REWRITE';

export interface OptimizationSuggestion {
  type: OptimizationType;
  title: string;
  rationale: string;
  /** A concrete, dialect-aware statement (index DDL or rewritten query) ready to apply as a draft. */
  sql: string;
}

export type SubmissionReason =
  | 'USER_SUBMITTED'
  | 'AI_SUGGESTION'
  | 'EMERGENCY_ACCESS'
  | 'RECURRING'
  /** Drafted from an automatic suggestion mined from the org's approved history (#776). */
  | 'HISTORY_SUGGESTION';

/**
 * One automatic query suggestion (#776) — a draft mined from the organisation's own approved
 * history, already filtered to what the caller may run. Counts, never submitter identities.
 */
export interface QuerySuggestion {
  id: string;
  sql: string;
  query_type: QueryType;
  referenced_tables: string[];
  approved_count: number;
  distinct_submitter_count: number;
  first_submitted_at: string;
  last_submitted_at: string;
}

export interface QuerySuggestionList {
  suggestions: QuerySuggestion[];
}

export interface AiAnalysis {
  risk_level: RiskLevel;
  risk_score: number;
  summary: string;
  issues: AiIssue[];
  affects_rows?: number;
  prompt_tokens?: number;
  completion_tokens?: number;
  optimizations?: OptimizationSuggestion[];
}

/** One node of a dry-run execution plan tree (AF-445). */
export interface QueryPlanNode {
  operation: string;
  target?: string | null;
  estimated_rows?: number | null;
  estimated_cost?: number | null;
  detail?: string | null;
  children: QueryPlanNode[];
  /**
   * The engine's remaining native plan fields for this node, keyed by the engine's own field
   * name (#1341) — index choice, partitions, cost components. Absent on older stored estimates.
   */
  attributes?: Record<string, string> | null;
}

/** An engine's native tabular plan (#1341) — MySQL / MariaDB's classic EXPLAIN grid. */
export interface QueryPlanTable {
  columns: string[];
  /** One array per row, ordered like `columns`; a cell is null where the engine reported NULL. */
  rows: (string | null)[][];
}

/** Result of `POST /queries/dry-run` — a non-committing EXPLAIN plan + estimated impact (AF-445). */
export interface QueryDryRunResult {
  supported: boolean;
  engine_id: string;
  query_type?: QueryType | null;
  estimated_rows?: number | null;
  /** Warehouse-native scan estimate in raw bytes (AF-634); null for engines without one. */
  estimated_bytes_scanned?: number | null;
  plan?: QueryPlanNode | null;
  raw_plan?: string | null;
  /** Localized reason when `supported` is false (engine has no plan concept). */
  unsupported_reason?: string | null;
  duration_ms: number;
  /** Native tabular plan where the engine has one (MySQL / MariaDB); absent otherwise. */
  plan_table?: QueryPlanTable | null;
}

export interface GeneratedSql {
  sql: string;
  ai_provider: AiProvider;
  ai_model: string;
  prompt_tokens: number;
  completion_tokens: number;
  /** Editor syntax id for the draft (matches engineModes ids: sql/shell/json/cli/cql/…). */
  syntax: string;
}

export interface QueryRequest {
  id: string;
  datasource_id: string;
  datasource_name: string;
  db_type: DbType;
  submitted_by: string;
  submitter_name: string;
  submitter_email: string;
  sql: string;
  query_type: QueryType;
  status: QueryStatus;
  risk_level: RiskLevel;
  risk_score: number;
  justification: string;
  created_at: string;
  rows_affected: number | null;
  duration_ms: number | null;
  ai_summary: string;
  ai_issues: AiIssue[];
}

export interface UserRef {
  id: string;
  email: string;
  display_name: string;
}

export interface DatasourceRef {
  id: string;
  name: string;
}

/** The declined query or API request that a resubmission replaces (#1456). */
export interface ResubmissionSource {
  id: string;
  status: QueryStatus;
}

export interface QueryListItem {
  id: string;
  datasource: DatasourceRef;
  submitted_by: UserRef;
  query_type: QueryType;
  status: QueryStatus;
  risk_level: RiskLevel | null;
  risk_score: number | null;
  ai_failed: boolean;
  scheduled_for: string | null;
  recurring: boolean;
  recurring_parent_id: string | null;
  created_at: string;
  application_name?: string | null;
  application_name_source?: ApplicationNameSource | null;
  /** The declined query this one replaces (#1456); absent when none. */
  resubmission_of_id?: string | null;
}

/**
 * Where a request's calling application came from (#938): the API key (trustworthy) or the
 * caller-supplied `X-AccessFlow-Application` header (client-controlled, shown as untrusted).
 */
export type ApplicationNameSource = 'API_KEY' | 'HEADER';

export interface AiAnalysisDetail {
  id: string;
  risk_level: RiskLevel;
  risk_score: number;
  summary: string;
  issues: AiIssue[];
  optimizations: OptimizationSuggestion[];
  missing_indexes_detected: boolean;
  affects_row_estimate: number | null;
  ai_provider: AiProvider;
  ai_model: string;
  prompt_tokens: number;
  completion_tokens: number;
  failed: boolean;
  error_message: string | null;
}

/** Persisted pre-flight cost / blast-radius estimate on a submitted query (AF-624). */
export interface CostEstimateDetail {
  id: string;
  engine_id: string | null;
  query_type: QueryType | null;
  supported: boolean;
  estimated_rows: number | null;
  affected_row_count: number | null;
  scan_type: string | null;
  estimated_cost: number | null;
  plan: QueryPlanNode | null;
  raw_plan: string | null;
  unsupported_reason: string | null;
  failed: boolean;
  error_message: string | null;
  duration_ms: number | null;
  /** Warehouse engines' pre-flight scan estimate in raw bytes (#941); omitted when none. */
  estimated_bytes_scanned?: number | null;
}

/** The bytes-scanned cap that applied when a query left PENDING_AI (#941). */
export interface BytesScannedCapDetail {
  limit: number;
  source: BytesScannedCapSource;
  outcome: BytesScannedCapOutcome;
}

/**
 * Advisory approval-outcome prediction persisted for a query in review (AF-645). A triage signal
 * only — it never approves, rejects, or feeds any decision path. Exactly one shape applies:
 * a `probability` in [0,1], a `skipped` sentinel carrying a machine token the client localizes
 * (`DISABLED` | `MODEL_NOT_SERVING`), or a `failed` sentinel.
 */
export type ApprovalPredictionSkipReason = 'DISABLED' | 'MODEL_NOT_SERVING';

export interface ApprovalPredictionDetail {
  id: string;
  probability?: number | null;
  skipped: boolean;
  skipped_reason?: ApprovalPredictionSkipReason | null;
  failed: boolean;
  created_at: string;
}

/**
 * A reviewer and their role name (#1312). On a decision's reviewer it is the role held when
 * deciding (#1368; the current role for an older decision); elsewhere it is the current role.
 */
export interface ReviewerRef extends UserRef {
  role?: string | null;
}

export type ReviewStageState = 'COMPLETED' | 'CURRENT' | 'UPCOMING';

/** A plan rule still waiting: a named approver (`user`) or any holder of a role (`role`). */
export interface PendingApprover {
  user?: ReviewerRef | null;
  role?: string | null;
}

export interface ReviewStageProgress {
  stage: number;
  approvals_granted: number;
  state: ReviewStageState;
  pending_approvers: PendingApprover[];
}

/** Approval progress of a query in review (#1312); absent in every other status. */
export interface ReviewProgress {
  current_stage: number;
  required_approvals: number;
  stages: ReviewStageProgress[];
}

export interface ReviewDecisionDetail {
  id: string;
  reviewer: ReviewerRef;
  decision: ReviewDecisionType;
  comment: string | null;
  stage: number;
  decided_at: string;
  /**
   * The delegator whose authority the reviewer borrowed under an out-of-office delegation (#622),
   * or null for a decision taken under the reviewer's own authority.
   */
  on_behalf_of?: UserRef | null;
}

/** The one rule that decided a query leaving `PENDING_AI` (#1449) — `QueryDecisionCause.java`. */
export type QueryDecisionCause =
  | 'ROUTING_POLICY_APPROVED'
  | 'ROUTING_POLICY_REJECTED'
  | 'ROUTING_POLICY_REQUIRED_REVIEW'
  | 'DECISION_HOOK_REJECTED'
  | 'DECISION_HOOK_REQUIRED_REVIEW'
  | 'GRANT_PRE_APPROVED'
  | 'REVIEW_PLAN_APPROVED'
  | 'REVIEW_PLAN_REQUIRES_REVIEW'
  | 'AI_ANALYSIS_FAILED'
  | 'BYTES_SCANNED_CAP_REJECTED'
  | 'DATA_BUDGET_REJECTED';

/** What else contributed to a query needing a reviewer (#1449) — `QueryDecisionFactor.java`. */
export type QueryDecisionFactor =
  | 'SQL_REVIEW_BLOCK'
  | 'BYTES_ESTIMATE_MISSING'
  | 'DATA_BUDGET_EXHAUSTED'
  | 'DECISION_HOOK_FAILED'
  | 'PRE_APPROVAL_WITHHELD'
  | 'PRE_APPROVAL_NOT_COVERING'
  | 'NO_REVIEW_PLAN';

export interface QueryDecisionExplanation {
  cause: QueryDecisionCause;
  factors: QueryDecisionFactor[];
}

export interface QueryDetail {
  id: string;
  datasource: DatasourceRef;
  db_type: DbType;
  submitted_by: UserRef;
  /** The human an API-key submitter acted for (#874); null for a human submission. */
  on_behalf_of?: { id: string; email: string | null } | null;
  /** The calling application (#938); absent when unknown. */
  application_name?: string | null;
  application_name_source?: ApplicationNameSource | null;
  sql_text: string;
  /**
   * The statement as actually executed (#937) — row-security / soft-delete rewrite with bound
   * values redacted as `?`, frozen on the query snapshot. Omitted when no rewrite occurred.
   */
  effective_sql?: string | null;
  query_type: QueryType;
  status: QueryStatus;
  justification: string;
  ai_analysis: AiAnalysisDetail | null;
  cost_estimate: CostEstimateDetail | null;
  approval_prediction?: ApprovalPredictionDetail | null;
  /**
   * Deterministic SQL review findings recorded at submission (#864). Always present on the wire
   * (an empty array when clean or not applicable); optional here so hand-built fixtures stay valid.
   */
  sql_review_findings?: SqlReviewFinding[];
  rows_affected: number | null;
  duration_ms: number | null;
  error_message: string | null;
  previous_run_id: string | null;
  review_plan_name: string | null;
  approval_timeout_hours: number | null;
  /** When the escalation job raised this request (#622); null when never escalated. */
  escalated_at?: string | null;
  /** The plan's escalation window in hours; null when escalation is off for the plan. */
  escalation_after_hours?: number | null;
  matched_policy: MatchedRoutingPolicy | null;
  approved_by_grant: ApprovedByGrant | null;
  review_decisions: ReviewDecisionDetail[];
  review_progress?: ReviewProgress | null;
  /** When the submitter may next nudge the reviewers (#1455); sent only to them, only in review. */
  nudge_available_at?: string | null;
  /** The declined query this one replaces, and the newest one that replaces it (#1456). */
  resubmission_of?: ResubmissionSource | null;
  resubmitted_as_id?: string | null;
  linked_tickets: LinkedTicketRef[];
  scheduled_for: string | null;
  recurrence_rule: string | null;
  recurrence_until: string | null;
  recurrence_next_run_at: string | null;
  recurrence_halted_reason: string | null;
  recurring_parent_id: string | null;
  created_at: string;
  updated_at: string;
  /** The bytes-scanned cap that applied (#941); omitted when none did. */
  bytes_scanned_cap?: BytesScannedCapDetail | null;
  /** What the external decision hook answered (#945); absent when none was consulted. */
  decision_hook?: QueryDecisionHookResult | null;
  /**
   * Why the query was approved, rejected or sent to review automatically (#1449). Recorded once and
   * never updated, so it does not reflect what reviewers did afterwards; absent when nothing decided
   * the query that way (break-glass, a recurring occurrence, an older query).
   */
  decision_explanation?: QueryDecisionExplanation | null;
}

/** One executed (or failed) occurrence of a recurring query series (#627). */
export interface QueryOccurrence {
  id: string;
  status: QueryStatus;
  rows_affected: number | null;
  execution_duration_ms: number | null;
  executed_at: string | null;
  error_message: string | null;
  created_at: string;
}

export interface QueryOccurrencePage {
  items: QueryOccurrence[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

/** A ticket auto-created in an external ticketing system for this query (AF-453). */
export interface LinkedTicketRef {
  id: string;
  system: 'SERVICENOW' | 'JIRA';
  trigger_event: string;
  external_key: string;
  url: string | null;
  status: string;
  resolution: string | null;
  created_at: string;
  updated_at: string;
}

/** Provenance of a grant-covered auto-approval (#582), surfaced on the query detail. */
export interface ApprovedByGrant {
  grant_id: string;
  approver_id: string | null;
  approver_email: string | null;
  approved_at: string | null;
  expires_at: string | null;
}

/** Who decided a query's routing decision (#945). */
export type RoutingDecisionSource = 'POLICY' | 'DECISION_HOOK';

/**
 * The routing policy — or, since #945, the external decision hook — that auto-decided a query,
 * surfaced on the detail timeline. When `source` is `DECISION_HOOK` the policy fields are null.
 */
export interface MatchedRoutingPolicy {
  policy_id: string | null;
  policy_name: string | null;
  action: RoutingAction;
  reason: string | null;
  source?: RoutingDecisionSource;
  decision_hook_id?: string | null;
}

// --- External policy decision hook (#945) ---

/** What a decision hook concluded. There is deliberately no approve. */
export type DecisionHookOutcome = 'ALLOW' | 'ESCALATE' | 'REQUIRE_APPROVALS' | 'REJECT' | 'FAILED';

/** Why a decision hook call counted as FAILED — every one sends the query to human review. */
export type DecisionHookFailure =
  | 'TIMEOUT'
  | 'TRANSPORT_ERROR'
  | 'NON_2XX'
  | 'UNPARSEABLE'
  | 'SIGNATURE_MISMATCH'
  | 'INVALID_DECISION'
  | 'SSRF_BLOCKED'
  | 'CIRCUIT_OPEN';

/** `GET /admin/decision-hooks` element. The signing secret is never returned. */
export interface DecisionHook {
  id: string;
  organization_id: string;
  /** Absent for the organization default. */
  datasource_id?: string | null;
  name: string;
  endpoint_url: string;
  timeout_ms: number;
  include_sql: boolean;
  enabled: boolean;
  secret_configured: boolean;
  version: number;
  created_at: string;
  updated_at: string;
}

/** Body of `POST` / `PUT /admin/decision-hooks`. On update an omitted `secret` keeps the stored one. */
export interface DecisionHookWriteRequest {
  name: string;
  datasource_id: string | null;
  endpoint_url: string;
  timeout_ms: number;
  secret?: string;
  include_sql: boolean;
  enabled: boolean;
}

/** `POST /admin/decision-hooks/{id}/test` response. */
export interface DecisionHookTestResult {
  outcome: DecisionHookOutcome;
  failure?: DecisionHookFailure | null;
  requested_approvals?: number | null;
  reason?: string | null;
  http_status?: number | null;
  latency_ms: number;
}

/** What the decision hook answered for one query, on the query detail. */
export interface QueryDecisionHookResult {
  decision_hook_id: string;
  decision_hook_name: string;
  outcome: DecisionHookOutcome;
  failure?: DecisionHookFailure | null;
  requested_approvals?: number | null;
  reason?: string | null;
  http_status?: number | null;
  latency_ms: number;
  evaluated_at: string;
}

/**
 * Typed, attribute-based condition tree mirroring the backend {@code routing_policy.condition}
 * JSONB wire shape (snake_case, "type"-discriminated).
 */
export type RoutingCondition =
  | { type: 'and'; children: RoutingCondition[] }
  | { type: 'or'; children: RoutingCondition[] }
  | { type: 'not'; child: RoutingCondition }
  | { type: 'query_type'; any_of: QueryType[] }
  | { type: 'referenced_table'; globs: string[] }
  | { type: 'risk_level'; any_of: RiskLevel[] }
  | { type: 'risk_score'; operator: ComparisonOperator; value: number }
  | { type: 'requester_role'; any_of: string[] }
  | { type: 'requester_group'; group_ids: string[] }
  | { type: 'time_of_day'; start_minute_of_day: number; end_minute_of_day: number }
  | { type: 'day_of_week'; any_of: Weekday[] }
  | { type: 'has_where'; expected: boolean }
  | { type: 'has_limit'; expected: boolean }
  | { type: 'query_shape'; any_of: QueryShape[] }
  | { type: 'transactional'; expected: boolean }
  | { type: 'source_ip'; cidrs: string[] }
  | { type: 'user_agent'; patterns: string[] }
  | { type: 'time_since_last_approval'; operator: ComparisonOperator; minutes: number }
  | { type: 'cicd_origin'; expected: boolean }
  | { type: 'estimated_rows'; operator: ComparisonOperator; value: number }
  | { type: 'estimated_bytes_scanned'; operator: ComparisonOperator; value: number }
  | { type: 'data_budget_used_percent'; operator: ComparisonOperator; value: number }
  | { type: 'scan_type'; patterns: string[] };

export interface RoutingPolicy {
  id: string;
  organization_id: string;
  datasource_id: string | null;
  name: string;
  description: string | null;
  priority: number;
  enabled: boolean;
  condition: RoutingCondition;
  action: RoutingAction;
  required_approvals: number | null;
  reason: string | null;
  version: number;
  created_at: string;
  updated_at: string;
}

export interface RoutingPolicyWriteRequest {
  name: string;
  description?: string | null;
  datasource_id?: string | null;
  priority: number;
  enabled: boolean;
  condition: RoutingCondition;
  action: RoutingAction;
  required_approvals?: number | null;
  reason?: string | null;
}

/* ---- Deterministic SQL review (#865, epic #860) ----------------------------------------------
 * Rule severities: OFF is never evaluated, WARN is reported only, BLOCK is reported and suppresses
 * every auto-approve path — it never rejects. Findings carry a `line_number` only when JSqlParser
 * gives the construct a position (absent for BEGIN … COMMIT envelope members). Messages arrive
 * localized from the backend; the client never formats a rule message itself.
 * -------------------------------------------------------------------------------------------- */

export type SqlReviewSeverity = 'OFF' | 'WARN' | 'BLOCK';
/** A recorded finding is never OFF — OFF rules are not evaluated. */
export type SqlReviewFindingSeverity = Exclude<SqlReviewSeverity, 'OFF'>;
export type SqlReviewRuleCategory =
  | 'STATEMENT_SAFETY'
  | 'PERFORMANCE'
  | 'SCHEMA_CHANGE'
  | 'DATA_PROTECTION';

export interface SqlReviewFinding {
  rule_id: string;
  severity: SqlReviewFindingSeverity;
  /** Zero-based statement inside a BEGIN … COMMIT envelope; 0 for a single statement. */
  statement_index: number;
  /** One-based line of the offending construct; absent when the parser gives no position. */
  line_number?: number;
  message: string;
}

/** `POST /sql-review/evaluate` — `applicable` is false for engines the rule catalog does not cover. */
export interface SqlReviewEvaluation {
  applicable: boolean;
  findings: SqlReviewFinding[];
}

export interface SqlReviewEvaluateInput {
  datasource_id: string;
  sql: string;
}

export interface SqlReviewRuleParam {
  key: string;
  required: boolean;
  defaults: string[];
  /** Whole-string regular expression every entry must match. */
  value_pattern: string;
}

/**
 * One rule from `GET /sql-review/rules`. A built-in's `name` / `description` arrive localized; an
 * enabled organization custom rule (#1009) carries `custom: true` and its own text, as written.
 */
export interface SqlReviewRule {
  rule_id: string;
  category: SqlReviewRuleCategory;
  default_severity: SqlReviewSeverity;
  name: string;
  /** Absent on a custom rule saved without one. */
  description?: string;
  params: SqlReviewRuleParam[];
  custom?: boolean;
}

export interface SqlReviewRuleConfig {
  rule_id: string;
  severity: SqlReviewSeverity;
  /** Object of string arrays keyed by the rule's declared param keys; `{}` when none. */
  params: Record<string, string[]>;
}

export interface SqlReviewRuleset {
  id: string;
  organization_id: string;
  name: string;
  /** Absent (not null) when unset. */
  description?: string;
  /** Absent (not null) on the organization-wide default ruleset. */
  environment?: DatasourceEnvironment;
  enabled: boolean;
  /** Only the explicitly configured rules, ordered by rule_id; unlisted rules run at their default. */
  rules: SqlReviewRuleConfig[];
  created_at: string;
  updated_at: string;
}

export interface SqlReviewRuleConfigWriteRequest {
  rule_id: string;
  severity: SqlReviewSeverity;
  params?: Record<string, string[]>;
}

/** POST / PUT body — PUT is a full replace: an omitted `environment` makes the org-wide default. */
export interface SqlReviewRulesetWriteRequest {
  name: string;
  description?: string;
  environment?: DatasourceEnvironment;
  enabled: boolean;
  rules: SqlReviewRuleConfigWriteRequest[];
}

/* ---- SQL review custom rules (#1009–#1011, epic #1008) ---------------------------------------
 * An organization-defined rule: a condition tree over facts derived from the parsed statement,
 * plus a regex escape hatch. `rule_id` is always `custom_<slug>` and immutable after create.
 * -------------------------------------------------------------------------------------------- */

/** The `query_type` criterion also matches statements the classifier files as OTHER. */
export type SqlRuleQueryType = QueryType | 'OTHER';

export type SqlRuleExpectedOperand =
  | 'has_where'
  | 'has_limit'
  | 'has_order_by'
  | 'where_always_true'
  | 'join_without_condition'
  | 'like_leading_wildcard'
  | 'transactional';

export type SqlRuleConditionOperand =
  | 'query_type'
  | 'referenced_table'
  | 'referenced_column'
  | 'function_called'
  | SqlRuleExpectedOperand
  | 'sql_matches';

export type SqlRuleConditionLeaf =
  | { type: 'query_type'; any_of: SqlRuleQueryType[] }
  | { type: 'referenced_table'; globs: string[] }
  | { type: 'referenced_column'; globs: string[] }
  | { type: 'function_called'; names: string[] }
  | { type: SqlRuleExpectedOperand; expected: boolean }
  | { type: 'sql_matches'; pattern: string; ignore_case: boolean };

export type SqlRuleCondition =
  | SqlRuleConditionLeaf
  | { type: 'and'; children: SqlRuleCondition[] }
  | { type: 'or'; children: SqlRuleCondition[] }
  | { type: 'not'; child: SqlRuleCondition };

export interface SqlReviewCustomRule {
  id: string;
  organization_id: string;
  rule_id: string;
  name: string;
  /** Absent (not null) when unset. */
  description?: string;
  message: string;
  category: SqlReviewRuleCategory;
  default_severity: SqlReviewSeverity;
  enabled: boolean;
  condition: SqlRuleCondition;
  created_at: string;
  updated_at: string;
}

/** POST / PUT body — PUT is a full replace and may not change `rule_id`. */
export interface SqlReviewCustomRuleWriteRequest {
  rule_id: string;
  name: string;
  description?: string;
  message: string;
  category: SqlReviewRuleCategory;
  default_severity: SqlReviewSeverity;
  enabled: boolean;
  condition: SqlRuleCondition;
}

/** The relational dialects `POST /admin/sql-review-rules/test` accepts. */
export type SqlReviewTestDialect = 'POSTGRESQL' | 'MYSQL' | 'MARIADB' | 'ORACLE' | 'MSSQL';

/** `POST /admin/sql-review-rules/test` — evaluates an unsaved draft; persists nothing. */
export interface SqlReviewRuleTestRequest {
  rule: SqlReviewCustomRuleWriteRequest;
  sql: string;
  dialect?: SqlReviewTestDialect;
}

export interface SqlReviewRuleTestResponse {
  findings: SqlReviewFinding[];
}

/* ---- Policy simulator (AF-630) ---------------------------------------------------------------
 * A read-only dry run of a draft policy against the org's own historical query traffic. Every
 * simulation is an A/B: the corpus is evaluated once against the current policy set and once
 * against that set with the draft applied, and the response reports the diff between those two
 * runs — never against what actually happened, which is confounded by grants, break-glass and
 * review-plan fall-through. Approximations the replay cannot avoid are named in `caveats`.
 */

export type SimulationCaveat =
  | 'MEMBERSHIP_STATE_CURRENT'
  | 'ANOMALY_STATE_CURRENT'
  | 'COLUMN_MATCH_BARE_NAME'
  | 'ENGINE_CLASSIFICATION_UNAVAILABLE'
  // AF-859. Only the access explainer emits these two; the policy-simulator endpoints that feed
  // PolicySimulationDrawer never can. Mirrored here anyway so the union stays a complete mirror of
  // the backend enum rather than a partial one the next widening silently misreads.
  | 'COST_ESTIMATE_ABSENT'
  | 'CLIENT_CONTEXT_ABSENT'
  // AF-967. Emitted only by the API-call decision trace, for the same reason.
  | 'RESPONSE_SHAPE_ABSENT'
  // #1518. Emitted only by the access explainer.
  | 'AI_OUTCOME_MISMATCH'
  | 'AI_VERDICT_ABSENT';

/** The four routing effects plus NO_MATCH (falls through to the grant path and the review plan). */
export type RoutingSimulationOutcome = RoutingAction | 'NO_MATCH';

export type RowSecurityOutcome =
  | 'APPLIED'
  | 'DENY_ALL'
  | 'FAIL_CLOSED'
  | 'NOT_APPLICABLE'
  | 'UNKNOWN';

export type RowSecurityTransition =
  | 'UNCHANGED'
  | 'NEWLY_FILTERED'
  | 'NEWLY_DENY_ALL'
  | 'NEWLY_FAILS_CLOSED'
  | 'NO_LONGER_FILTERED'
  | 'UNCLASSIFIABLE';

export interface SimulationWindowRequest {
  from: string;
  to: string;
}

export interface RoutingSimulationRequest extends SimulationWindowRequest {
  datasource_id?: string | null;
  draft: {
    replaces_policy_id?: string | null;
    name: string;
    datasource_id?: string | null;
    priority: number;
    enabled: boolean;
    condition: RoutingCondition;
    action: RoutingAction;
    required_approvals?: number | null;
    reason?: string | null;
  };
}

/** `null` on an arm means no policy matched there. */
export interface SimulatedMatchedPolicy {
  action: RoutingSimulationOutcome;
  policy_id: string | null;
  policy_name: string;
  is_draft: boolean;
  required_approvals: number | null;
}

export interface RoutingSimulationResponse {
  period_from: string;
  period_to: string;
  datasource_id: string | null;
  evaluated_count: number;
  changed_count: number;
  /**
   * Rows excluded because AI analysis failed on them: production sends those straight to human
   * review without consulting routing, so replaying them would over-report. Outside evaluated_count.
   */
  skipped_ai_failed_count: number;
  truncated: boolean;
  outcome_deltas: {
    baseline_action: RoutingSimulationOutcome;
    simulated_action: RoutingSimulationOutcome;
    count: number;
  }[];
  user_impacts: {
    user_id: string;
    email: string;
    display_name: string | null;
    changed_count: number;
    simulated_actions: RoutingSimulationOutcome[];
  }[];
  samples: {
    query_request_id: string;
    submitted_by_email: string;
    datasource_name: string;
    query_type: QueryType;
    historical_status: QueryStatus;
    created_at: string;
    baseline: SimulatedMatchedPolicy | null;
    simulated: SimulatedMatchedPolicy | null;
  }[];
  caveats: SimulationCaveat[];
}

export interface RowSecuritySimulationRequest extends SimulationWindowRequest {
  draft: {
    replaces_policy_id?: string | null;
    table_name: string;
    column_name: string;
    operator: RowSecurityOperator;
    value_type: RowSecurityValueType;
    value_expression: string;
    applies_to_roles: string[];
    applies_to_group_ids: string[];
    applies_to_user_ids: string[];
    enabled: boolean;
  };
}

export interface RowSecuritySimulationResponse {
  period_from: string;
  period_to: string;
  datasource_id: string;
  evaluated_count: number;
  changed_count: number;
  unclassifiable_count: number;
  truncated: boolean;
  transition_counts: { transition: RowSecurityTransition; count: number }[];
  user_impacts: {
    user_id: string;
    email: string;
    display_name: string | null;
    newly_filtered_count: number;
    newly_denied_count: number;
    newly_fails_closed_count: number;
  }[];
  samples: {
    query_request_id: string;
    submitted_by_email: string;
    query_type: QueryType;
    created_at: string;
    transition: RowSecurityTransition;
    baseline_outcome: RowSecurityOutcome;
    simulated_outcome: RowSecurityOutcome;
    reason: string | null;
  }[];
  caveats: SimulationCaveat[];
}

export interface MaskingSimulationRequest extends SimulationWindowRequest {
  draft: {
    replaces_policy_id?: string | null;
    column_ref: string;
    strategy: MaskingStrategy;
    strategy_params: Record<string, string>;
    reveal_to_roles: string[];
    reveal_to_group_ids: string[];
    reveal_to_user_ids: string[];
    enabled: boolean;
  };
}

export interface MaskingSimulationResponse {
  period_from: string;
  period_to: string;
  datasource_id: string;
  evaluated_count: number;
  changed_count: number;
  newly_masked_count: number;
  newly_revealed_count: number;
  truncated: boolean;
  user_impacts: {
    user_id: string;
    email: string;
    display_name: string | null;
    newly_masked_columns: string[];
    newly_revealed_columns: string[];
    affected_query_count: number;
  }[];
  column_impacts: {
    column_name: string;
    newly_masked_query_count: number;
    newly_revealed_query_count: number;
  }[];
  samples: {
    query_request_id: string;
    submitted_by_email: string;
    created_at: string;
    newly_masked_columns: string[];
    newly_revealed_columns: string[];
  }[];
  caveats: SimulationCaveat[];
}

export interface ReorderRoutingPoliciesRequest {
  ordered_ids: string[];
}

export interface QueryDiffResponse {
  current_run_id: string;
  previous_run_id: string;
  rows_affected_delta: number | null;
  execution_ms_delta: number | null;
  row_count_delta: number | null;
}

export interface PaginatedResponse<T> {
  content: T[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
  last: boolean;
}

export interface QueryResultColumn {
  name: string;
  type: string;
  restricted?: boolean;
}

export type TruncatedReason = 'ROW_LIMIT' | 'BYTE_LIMIT' | 'DATA_BUDGET';

export interface QueryResultsPage {
  columns: QueryResultColumn[];
  rows: unknown[][];
  row_count: number;
  truncated: boolean;
  truncated_reason?: TruncatedReason | null;
  page: number;
  size: number;
}

export interface SubmitQueryResponse {
  id: string;
  status: QueryStatus;
  ai_analysis: AiAnalysisDetail | null;
  review_plan: unknown | null;
  estimated_review_completion: string | null;
}

export interface ExecuteQueryResponse {
  id: string;
  status: QueryStatus;
  rows_affected: number | null;
  duration_ms: number | null;
}

export interface AuditEvent {
  id: string;
  organization_id: string;
  actor_id: string | null;
  actor_email: string | null;
  actor_display_name: string | null;
  /**
   * The person an API-key caller acted for (#874), resolved from `metadata.on_behalf_of_user_id`
   * (#875). Absent when the row carries no attribution or the user is gone.
   */
  on_behalf_of_email?: string | null;
  action: string;
  resource_type: string;
  resource_id: string | null;
  metadata: Record<string, unknown>;
  ip_address: string | null;
  user_agent: string | null;
  created_at: string;
}

export type AuditLogPage = PageEnvelope<AuditEvent>;

/** A list whose columns the user can choose (#1506); the server's `SavedViewList` has the same names. */
export type ListKey = 'queries' | 'audit_log' | 'reviews_queries';

/**
 * What a saved view restores (#1507). The server stores it without reading it, and another version of
 * the app may have written it: read it through `parseViewState`, never directly.
 */
export interface SavedViewState {
  v: number;
  /** The list's URL parameters that differ from their defaults, without dates and page. */
  filters: Record<string, string>;
  /** Only on a list that offers a sort. */
  sort?: string;
  hidden_columns: string[];
}

export interface SavedView {
  id: string;
  list: ListKey;
  name: string;
  is_default: boolean;
  state: Record<string, unknown>;
  created_at: string;
  updated_at: string;
}

/** A write replaces all three fields. */
export interface SaveSavedViewInput {
  name: string;
  is_default: boolean;
  state: SavedViewState | SavedView['state'];
}

export interface AuditLogFilters {
  actor_id?: string;
  /** Rows whose metadata names this person as the on-behalf-of principal (#874). */
  on_behalf_of_user_id?: string;
  /** Rows whose metadata names this calling application (#938), exact match. */
  application_name?: string;
  action?: string;
  resource_type?: string;
  resource_id?: string;
  from?: string;
  to?: string;
  page?: number;
  size?: number;
  sort?: string;
}

export interface AuditChainResult {
  ok: boolean;
  rows_checked: number;
  first_bad_row_id: string | null;
  first_bad_created_at: string | null;
  first_bad_reason: string | null;
}

export interface AuditChainFilters {
  from?: string;
  to?: string;
}

export interface UserListFilters {
  page?: number;
  size?: number;
  sort?: string;
  /** Server-side principal filter (#875); omitted = every principal. */
  principal_type?: PrincipalType;
  /** Matches the email or the display name (#1476); the server takes at most 100 characters. */
  q?: string;
}

export interface DatasourcePermission {
  id: string;
  datasource_id: string;
  user_id: string;
  user_email: string;
  user_display_name: string;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  can_break_glass: boolean;
  row_limit_override: number | null;
  bytes_scanned_limit_override?: number | null;
  allowed_schemas: string[] | null;
  allowed_tables: string[] | null;
  restricted_columns: string[] | null;
  denied_columns?: string[] | null;
  denied_schemas?: string[] | null;
  denied_tables?: string[] | null;
  denied_shapes?: QueryShape[] | null;
  expires_at: string | null;
  created_by: string;
  created_at: string;
}

export interface DatasourceGroupPermission {
  id: string;
  datasource_id: string;
  group_id: string;
  group_name: string;
  member_count: number;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  can_break_glass: boolean;
  row_limit_override: number | null;
  bytes_scanned_limit_override?: number | null;
  allowed_schemas: string[] | null;
  allowed_tables: string[] | null;
  restricted_columns: string[] | null;
  denied_columns?: string[] | null;
  denied_schemas?: string[] | null;
  denied_tables?: string[] | null;
  denied_shapes?: QueryShape[] | null;
  expires_at: string | null;
  created_by: string;
  created_at: string;
}

export interface MaskingPolicy {
  id: string;
  datasource_id: string;
  column_ref: string;
  strategy: MaskingStrategy;
  strategy_params: Record<string, string>;
  reveal_to_roles: string[];
  reveal_to_group_ids: string[];
  reveal_to_user_ids: string[];
  enabled: boolean;
  created_at: string;
  updated_at: string;
}

export interface CreateMaskingPolicyInput {
  column_ref: string;
  strategy: MaskingStrategy;
  strategy_params?: Record<string, string>;
  reveal_to_roles?: string[];
  reveal_to_group_ids?: string[];
  reveal_to_user_ids?: string[];
  enabled?: boolean;
}

export type UpdateMaskingPolicyInput = CreateMaskingPolicyInput;

export type RowSecurityOperator =
  | 'EQUALS'
  | 'NOT_EQUALS'
  | 'LESS_THAN'
  | 'LESS_THAN_OR_EQUAL'
  | 'GREATER_THAN'
  | 'GREATER_THAN_OR_EQUAL'
  | 'IN'
  | 'NOT_IN';

export type RowSecurityValueType = 'VARIABLE' | 'LITERAL';

export interface RowSecurityPolicy {
  id: string;
  datasource_id: string;
  table_name: string;
  column_name: string;
  operator: RowSecurityOperator;
  value_type: RowSecurityValueType;
  value_expression: string;
  applies_to_roles: string[];
  applies_to_group_ids: string[];
  applies_to_user_ids: string[];
  enabled: boolean;
  created_at: string;
  updated_at: string;
}

export interface CreateRowSecurityPolicyInput {
  table_name: string;
  column_name: string;
  operator: RowSecurityOperator;
  value_type: RowSecurityValueType;
  value_expression: string;
  applies_to_roles?: string[];
  applies_to_group_ids?: string[];
  applies_to_user_ids?: string[];
  enabled?: boolean;
}

export type UpdateRowSecurityPolicyInput = CreateRowSecurityPolicyInput;

// --- #934: per-table row-limit policies ---

export interface RowLimitPolicy {
  id: string;
  datasource_id: string;
  /** Omitted when the policy matches the table in any schema. */
  schema_name?: string | null;
  table_name: string;
  max_rows: number;
  applies_to_roles: string[];
  applies_to_group_ids: string[];
  applies_to_user_ids: string[];
  enabled: boolean;
  created_at: string;
  updated_at: string;
}

export interface CreateRowLimitPolicyInput {
  schema_name?: string | null;
  table_name: string;
  max_rows: number;
  applies_to_roles?: string[];
  applies_to_group_ids?: string[];
  applies_to_user_ids?: string[];
  enabled?: boolean;
}

export type UpdateRowLimitPolicyInput = CreateRowLimitPolicyInput;

// --- #942: per-user data-volume budgets ---

export type DataBudgetBreachAction = 'REJECT' | 'REQUIRE_REVIEW';

export interface DataBudget {
  id: string;
  datasource_id: string;
  name: string;
  /** Omitted when the budget does not bound rows. */
  max_rows?: number | null;
  /** Omitted when the budget does not bound result bytes. */
  max_bytes?: number | null;
  window_minutes: number;
  breach_action: DataBudgetBreachAction;
  warn_threshold_percent?: number | null;
  applies_to_roles: string[];
  applies_to_group_ids: string[];
  applies_to_user_ids: string[];
  enabled: boolean;
  created_at: string;
  updated_at: string;
}

export interface DataBudgetInput {
  name: string;
  max_rows?: number | null;
  max_bytes?: number | null;
  window_minutes: number;
  breach_action: DataBudgetBreachAction;
  warn_threshold_percent?: number | null;
  applies_to_roles?: string[];
  applies_to_group_ids?: string[];
  applies_to_user_ids?: string[];
  enabled: boolean;
}

export interface DataBudgetConsumption {
  id: string;
  name: string;
  max_rows?: number | null;
  max_bytes?: number | null;
  window_minutes: number;
  breach_action: DataBudgetBreachAction;
  warn_threshold_percent?: number | null;
  used_rows: number;
  used_bytes: number;
  remaining_rows?: number | null;
  remaining_bytes?: number | null;
  used_percent: number;
  exhausted: boolean;
}

/** A user's standing on one datasource; `budgets` is empty when none applies. */
export interface DataBudgetStatus {
  datasource_id: string;
  datasource_name?: string | null;
  exhausted: boolean;
  breach_action?: DataBudgetBreachAction | null;
  remaining_rows?: number | null;
  remaining_bytes?: number | null;
  used_percent?: number | null;
  budgets: DataBudgetConsumption[];
}

// --- AF-626: result-export governance & DLP ---

export type ExportPolicyMode = 'ALLOW' | 'WATERMARK' | 'ROW_CAP' | 'DENY_CLASSIFIED';

export type ResultExportFormat = 'CSV' | 'PDF';

export interface ExportPolicy {
  id: string;
  datasource_id: string;
  mode: ExportPolicyMode;
  row_cap: number | null;
  deny_classifications: DataClassification[];
  applies_to_roles: string[];
  applies_to_group_ids: string[];
  applies_to_user_ids: string[];
  enabled: boolean;
  created_at: string;
  updated_at: string;
}

export interface CreateExportPolicyInput {
  mode: ExportPolicyMode;
  row_cap?: number;
  deny_classifications?: DataClassification[];
  applies_to_roles?: string[];
  applies_to_group_ids?: string[];
  applies_to_user_ids?: string[];
  enabled?: boolean;
}

export type UpdateExportPolicyInput = CreateExportPolicyInput;

/** Server-computed export decision for the caller on one query's results. */
export interface ExportDecision {
  allowed: boolean;
  effective_mode: ExportPolicyMode;
  row_cap: number | null;
  watermark: boolean;
  policy_ids: string[];
  classifications_present: DataClassification[];
}

export type DataClassification = 'PII' | 'PCI' | 'PHI' | 'GDPR' | 'FINANCIAL' | 'SENSITIVE';

export interface DataClassificationTag {
  id: string;
  datasource_id: string;
  table_name: string;
  column_name: string | null;
  classification: DataClassification;
  note: string | null;
  created_at: string;
  updated_at: string;
}

export interface CreateDataClassificationTagInput {
  table_name: string;
  column_name?: string;
  classifications: DataClassification[];
  note?: string;
  apply_masking?: boolean;
}

export interface ClassificationReviewPosture {
  requires_ai_review: boolean;
  requires_human_approval: boolean;
  min_approvals: number;
  driven_by: DataClassification[];
}

export interface ClassificationMaskingSuggestion {
  column_ref: string;
  classification: DataClassification;
  suggested_strategy: MaskingStrategy;
  suggested_params: Record<string, string>;
  already_applied: boolean;
}

export interface DataClassificationDerivation {
  suggested_review_posture: ClassificationReviewPosture;
  masking_suggestions: ClassificationMaskingSuggestion[];
}

export interface OrganizationDataClassification {
  id: string;
  datasource_id: string;
  datasource_name: string | null;
  table_name: string;
  column_name: string | null;
  classification: DataClassification;
  note: string | null;
  created_at: string;
  updated_at: string;
}

// --- AF-459: compliance reporting ---

export type ComplianceReportType = 'CLASSIFIED_ACCESS' | 'REGULATORY_AUDIT_TRAIL' | 'DEPLOYMENT_METRICS';
export type ComplianceReportFormat = 'PDF' | 'CSV';

export interface MatchedClassification {
  table_name: string;
  column_name: string | null;
  classification: DataClassification;
}

export interface ClassifiedAccessRow {
  query_request_id: string;
  datasource_id: string;
  datasource_name: string | null;
  submitted_by: string;
  submitter_email: string | null;
  query_type: QueryType;
  referenced_tables: string[];
  matched: MatchedClassification[];
  rows_affected: number | null;
  executed_at: string;
}

export interface ComplianceApprover {
  email: string | null;
  display_name: string | null;
  decision: string;
  decided_at: string | null;
}

export interface RegulatoryAuditTrailRow {
  query_request_id: string;
  datasource_id: string;
  datasource_name: string | null;
  submitted_by: string;
  submitter_email: string | null;
  query_type: QueryType;
  sql_text: string;
  approvers: ComplianceApprover[];
  executed_at: string;
  /** Effective executed statement (#937); omitted when no rewrite occurred. */
  effective_sql?: string | null;
}

/**
 * One (pipeline, environment) pair of the DEPLOYMENT_METRICS compliance report (#986). Null
 * percentiles / rates / lead-time source are omitted on the wire.
 */
export interface DeploymentMetricsReportRow {
  pipeline_id: string;
  pipeline_name: string;
  environment_id: string;
  environment_name: string;
  deployments: number;
  lead_time_p50_seconds?: number | null;
  lead_time_p95_seconds?: number | null;
  lead_time_source?: LeadTimeSource | null;
  change_failure_rate?: number | null;
  failed: number;
  rolled_back: number;
  unreported: number;
  time_to_restore_p50_seconds?: number | null;
  time_to_restore_p95_seconds?: number | null;
  open_incidents: number;
  approval_latency_p50_seconds?: number | null;
  approval_latency_p95_seconds?: number | null;
  timeout_rate?: number | null;
  timed_out: number;
  break_glass_count: number;
}

export interface ComplianceReport {
  type: ComplianceReportType;
  organization_id: string;
  period_from: string;
  period_to: string;
  generated_at: string;
  datasource_id: string | null;
  classified_access: ClassifiedAccessRow[];
  audit_trail: RegulatoryAuditTrailRow[];
  deployment_metrics: DeploymentMetricsReportRow[];
  row_count: number;
  truncated: boolean;
}

export interface ComplianceSigningCertificate {
  algorithm: string;
  public_key_pem: string;
}

export interface NotificationChannelEmailConfig {
  smtp_host: string;
  smtp_port: number;
  smtp_user?: string;
  smtp_password?: string;
  smtp_tls?: boolean;
  from_address: string;
  from_name?: string;
}
export interface NotificationChannelSlackConfig {
  webhook_url: string;
  channel?: string;
  mention_users?: string[];
}
export interface NotificationChannelWebhookConfig {
  url: string;
  secret?: string;
  timeout_seconds?: number;
}
export interface NotificationChannelPagerDutyConfig {
  routing_key?: string;
  default_severity: 'critical' | 'error' | 'warning' | 'info';
  // Mirrors the backend PagerDutyTrigger enum exactly — a value the form cannot represent is a
  // channel an admin can provision via bootstrap or the API but never edit here.
  triggers: Array<
    | 'CRITICAL_RISK'
    | 'REVIEW_TIMEOUT'
    | 'ANOMALY'
    | 'BREAK_GLASS'
    | 'ESCALATION'
    | 'REVIEW_STALLED'
    | 'CONNECTOR_DOWN'
  >;
}
export type TicketingTrigger =
  | 'QUERY_REJECTED'
  | 'REVIEW_TIMEOUT'
  | 'QUERY_ESCALATED'
  | 'DEPLOYMENT_SUBMITTED';
export interface NotificationChannelServiceNowConfig {
  instance_url: string;
  username: string;
  password?: string;
  assignment_group?: string;
  urgency?: number;
  triggers: TicketingTrigger[];
  bidirectional_sync?: boolean;
  webhook_secret?: string;
  approve_statuses?: string[];
  reject_statuses?: string[];
}
export interface NotificationChannelJiraConfig {
  base_url: string;
  user_email: string;
  api_token?: string;
  project_key: string;
  issue_type?: string;
  triggers: TicketingTrigger[];
  bidirectional_sync?: boolean;
  webhook_secret?: string;
  approve_statuses?: string[];
  reject_statuses?: string[];
}

export type NotificationChannelConfig =
  | NotificationChannelEmailConfig
  | NotificationChannelSlackConfig
  | NotificationChannelWebhookConfig
  | NotificationChannelPagerDutyConfig
  | NotificationChannelServiceNowConfig
  | NotificationChannelJiraConfig;

export interface NotificationChannel {
  id: string;
  organization_id: string;
  channel_type: ChannelType;
  name: string;
  active: boolean;
  config: Record<string, unknown>;
  created_at: string;
}

export interface CreateNotificationChannelInput {
  name: string;
  channel_type: ChannelType;
  config: Record<string, unknown>;
}

export interface UpdateNotificationChannelInput {
  name?: string;
  active?: boolean;
  config?: Record<string, unknown>;
}

export interface TestNotificationChannelInput {
  email?: string;
}

export interface TestNotificationResult {
  status: 'OK' | 'ERROR';
  detail: string;
}

// ── External audit sinks — SIEM & WORM streaming (#628) ─────────────────────

export type AuditSinkType = 'SPLUNK_HEC' | 'SYSLOG_CEF' | 'HTTPS_BATCH' | 'S3_OBJECT_LOCK';

export interface AuditSinkSplunkHecConfig {
  url: string;
  /** Write-only; comes back masked as "********". */
  token?: string;
  index?: string;
  source?: string;
}
export interface AuditSinkSyslogCefConfig {
  host: string;
  port: number;
  protocol: 'TCP' | 'TLS';
}
export interface AuditSinkHttpsBatchConfig {
  url: string;
  /** Write-only; comes back masked as "********". */
  secret?: string;
}
export interface AuditSinkS3ObjectLockConfig {
  bucket: string;
  region: string;
  access_key_id: string;
  /** Write-only; comes back masked as "********". */
  secret_access_key?: string;
  retention_days: number;
  prefix?: string;
  endpoint?: string;
  retention_mode?: 'COMPLIANCE' | 'GOVERNANCE';
  /** ISO-8601 duration, default PT15M. */
  segment_max_age?: string;
}

export type AuditSinkConfig =
  | AuditSinkSplunkHecConfig
  | AuditSinkSyslogCefConfig
  | AuditSinkHttpsBatchConfig
  | AuditSinkS3ObjectLockConfig;

export interface AuditSink {
  id: string;
  organization_id: string;
  name: string;
  type: AuditSinkType;
  config: Record<string, unknown>;
  enabled: boolean;
  cursor_created_at: string;
  last_success_at: string | null;
  last_error: string | null;
  consecutive_failures: number;
  next_attempt_at: string | null;
  behind_count: number;
  /** True when behind_count hit the keyset-count cap — display "1000+". */
  behind_count_capped: boolean;
  created_at: string;
  updated_at: string;
}

export interface CreateAuditSinkInput {
  name: string;
  type: AuditSinkType;
  config: Record<string, unknown>;
}

export interface UpdateAuditSinkInput {
  name?: string;
  enabled?: boolean;
  config?: Record<string, unknown>;
}

export interface TestAuditSinkResult {
  status: 'OK' | 'ERROR';
  detail: string;
}

export interface SchemaColumn {
  name: string;
  type: string;
  nullable: boolean;
  primary_key: boolean;
}
export interface ForeignKey {
  from_column: string;
  to_table: string;
  to_column: string;
}
export interface SchemaTable {
  name: string;
  columns: SchemaColumn[];
  foreign_keys: ForeignKey[];
}
export interface SchemaNamespace {
  name: string;
  tables: SchemaTable[];
}
export interface DatasourceSchema {
  schemas: SchemaNamespace[];
}

export interface SampleRowsColumn {
  name: string;
  type: string;
  restricted: boolean;
}
export interface SampleRowsResponse {
  columns: SampleRowsColumn[];
  rows: unknown[][];
  row_count: number;
  truncated: boolean;
  truncated_reason?: TruncatedReason | null;
  duration_ms: number;
}

export type UserNotificationEventType =
  | 'QUERY_SUBMITTED'
  | 'QUERY_APPROVED'
  | 'QUERY_REJECTED'
  | 'QUERY_ESCALATED'
  | 'QUERY_EXECUTED'
  | 'REVIEW_TIMEOUT'
  | 'REVIEW_ESCALATED'
  | 'REVIEW_NUDGE'
  | 'REVIEW_STAGE_ADVANCED'
  | 'AI_HIGH_RISK'
  | 'API_REQUEST_SUBMITTED'
  | 'API_REQUEST_APPROVED'
  | 'API_REQUEST_EXECUTED'
  | 'API_REQUEST_FAILED'
  | 'ACCESS_REQUEST_SUBMITTED'
  | 'ACCESS_REQUEST_APPROVED'
  | 'ACCESS_REQUEST_REJECTED'
  | 'ACCESS_GRANT_EXPIRED'
  | 'ACCESS_GRANT_REVOKED'
  | 'ANOMALY_DETECTED'
  | 'GRANT_STALE'
  | 'SENSITIVE_RESULT_EXPORTED'
  | 'BREAK_GLASS_EXECUTED'
  | 'WEEKLY_DIGEST'
  | 'ATTESTATION_CAMPAIGN_OPENED'
  | 'ERASURE_APPROVED'
  | 'DEPLOYMENT_SUBMITTED'
  | 'DEPLOYMENT_APPROVED'
  | 'DEPLOYMENT_REJECTED'
  | 'DEPLOYMENT_OUTCOME_FAILED'
  | 'DEPLOYMENT_BREAK_GLASS_EXECUTED'
  | 'DEPLOYMENT_VERIFICATION_FAILED'
  | 'SCHEMA_CHANGE_PROMOTION_SUBMITTED'
  | 'SCHEMA_CHANGE_PROMOTION_APPLIED'
  | 'SCHEMA_CHANGE_PROMOTION_FAILED'
  | 'SCHEMA_DRIFT_DETECTED'
  | 'DATA_BUDGET_THRESHOLD_REACHED'
  | 'DATA_BUDGET_EXHAUSTED'
  | 'API_CONNECTOR_OAUTH2_TOKEN_FAILED'
  | 'API_CONNECTOR_DRIFT'
  | 'API_CONNECTOR_UNHEALTHY'
  | 'API_CONNECTOR_BUDGET_EXCEEDED'
  | 'API_CONNECTOR_SECRET_STALE';

export interface UserNotificationPayload {
  query_id?: string;
  api_id?: string;
  datasource?: string;
  connector?: string;
  resource_kind?: AccessResourceKind;
  submitter?: string;
  submitter_name?: string;
  risk_level?: RiskLevel;
  reviewer?: string;
  reviewer_comment?: string;
  access_request_id?: string;
  /** On ACCESS_GRANT_EXPIRED / _REVOKED, when the requester still has direct access. */
  permission_retained?: boolean;
  requester?: string;
  requested_duration?: string;
  status?: AccessGrantStatus;
  expires_at?: string;
  export_classifications?: string;
  export_format?: string;
  deployment_id?: string;
  environment?: string;
  version?: string;
  outcome?: 'FAILED' | 'ROLLED_BACK';
  // #1026: DEPLOYMENT_VERIFICATION_FAILED only — the breached check and its failed-sample count.
  verification_detail?: string;
  schema_change_promotion_id?: string;
  change_set?: string;
  promotion_status?: 'APPLIED' | 'FAILED' | 'PARTIALLY_APPLIED' | 'IN_REVIEW';
  new_finding_count?: number;
  /** #1329 — API_CONNECTOR_DRIFT only: the drift was added read operations, already auto-accepted. */
  auto_accepted?: boolean;
  /** #942 — data-budget events: the budgeted datasource, the budget name and its usage. */
  datasource_id?: string;
  budget?: string;
  used_percent?: number;
  /** #895 — connector-scoped API events: the connector (its name rides in `datasource`) and the
   *  event detail (drift finding count, the last health-probe error, or "<spend> / <budget>"
   *  for a reached connector budget — #973). */
  connector_id?: string;
  detail?: string;
  /** ATTESTATION_CAMPAIGN_OPENED only — the campaign's name and its due instant (ISO-8601). */
  campaign?: string;
  due_at?: string;
  /** WEEKLY_DIGEST only — the digest's counts. A row recorded before the backend sent them has
   *  none. */
  total_queries?: number;
  pending_approvals?: number;
  open_anomalies?: number;
  open_suggestions?: number;
}

export interface UserNotification {
  id: string;
  event_type: UserNotificationEventType;
  query_request_id: string | null;
  api_request_id: string | null;
  deployment_request_id: string | null;
  /** #882 — the backend omits the key when null, like every other absent target. */
  schema_change_promotion_id?: string | null;
  payload: UserNotificationPayload;
  read: boolean;
  created_at: string;
  read_at: string | null;
}

export type UserNotificationPage = PageEnvelope<UserNotification>;

export interface UnreadCountResponse {
  count: number;
}

// API keys (MCP and programmatic access)
export interface ApiKey {
  id: string;
  name: string;
  key_prefix: string;
  created_at: string;
  last_used_at: string | null;
  expires_at: string | null;
  revoked_at: string | null;
  /** The calling application the key identifies (#938); absent when it names none. */
  application_name?: string | null;
}

export interface CreateApiKeyInput {
  name: string;
  expires_at?: string | null;
  application_name?: string | null;
}

export interface CreateApiKeyResponse {
  api_key: ApiKey;
  raw_key: string;
}

// ── Service accounts (epic #867, admin UI #875) ──────────────────────────────

/** Who declares the account: the admin UI, or the bootstrap reconciler's env spec. */
export type ServiceAccountSource = 'UI' | 'BOOTSTRAP';

/** UI-owned fields a PUT resets by name — `null` in the body means "unchanged", never "clear". */
export type ServiceAccountClearableField =
  | 'DESCRIPTION'
  | 'OWNER_USER_ID'
  | 'MCP_TOOL_ALLOW_LIST'
  | 'RATE_LIMIT_PER_MINUTE'
  | 'RATE_LIMIT_PER_DAY';

export type ServiceAccountDelegationStatus = 'ACTIVE' | 'EXPIRED' | 'REVOKED';

export interface ServiceAccountKey extends ApiKey {
  /** Declared by the bootstrap spec: can be neither revoked nor rotated from the UI. */
  bootstrap_declared: boolean;
}

/**
 * Nullable fields are *absent* on the wire (the backend serializes with `non_null` inclusion), so
 * every one of them is optional here and the helpers test with `== null`, never `=== null`.
 */
export interface ServiceAccount {
  id: string;
  email: string;
  display_name: string;
  role?: Role | null;
  role_id?: string | null;
  role_name: string;
  active: boolean;
  managed_by: ServiceAccountSource;
  description?: string | null;
  owner_user_id?: string | null;
  owner_email?: string | null;
  owner_display_name?: string | null;
  /** `null` = every tool, `[]` = none, else the allowed wire names (#872). */
  mcp_tool_allow_list?: string[] | null;
  /** `null` = the deployment default (#873). */
  rate_limit_per_minute?: number | null;
  rate_limit_per_day?: number | null;
  active_api_key_count: number;
  last_used_at?: string | null;
  last_login_at?: string | null;
  created_at: string;
  updated_at: string;
  /** Populated on a single-account read only; the list always returns `[]`. */
  api_keys: ServiceAccountKey[];
  /** Row-security `:user.<key>` attributes (#1130). Single-account read only; absent on the list. */
  attributes?: Record<string, string>;
}

export type ServiceAccountPage = PageEnvelope<ServiceAccount>;

export interface ServiceAccountListFilters {
  page?: number;
  size?: number;
  managed_by?: ServiceAccountSource;
}

export interface CreateServiceAccountInput {
  email: string;
  display_name: string;
  role?: Role | null;
  role_id?: string | null;
  description?: string | null;
  owner_user_id?: string | null;
  mcp_tool_allow_list?: string[] | null;
  rate_limit_per_minute?: number | null;
  rate_limit_per_day?: number | null;
}

export interface UpdateServiceAccountInput {
  display_name?: string;
  role?: Role | null;
  role_id?: string | null;
  active?: boolean;
  description?: string;
  owner_user_id?: string;
  mcp_tool_allow_list?: string[];
  rate_limit_per_minute?: number;
  rate_limit_per_day?: number;
  /** Replaces the whole map when sent; `{}` removes every attribute (#1130). */
  attributes?: Record<string, string>;
  clear?: ServiceAccountClearableField[];
}

export interface IssueServiceAccountKeyInput {
  name: string;
  expires_at?: string | null;
  /** On rotate, omitting it keeps the superseded key's application name (#938). */
  application_name?: string | null;
}

export interface IssuedServiceAccountKey {
  api_key: ServiceAccountKey;
  raw_key: string;
}

export interface RotateServiceAccountKeyInput extends IssueServiceAccountKeyInput {
  /** ISO-8601 duration the superseded key keeps working (default: the deployment's PT24H). */
  grace_period?: string | null;
}

export interface RotatedServiceAccountKey extends IssuedServiceAccountKey {
  /** The old key, now carrying the `expires_at` the grace window ends at. */
  superseded_key: ServiceAccountKey;
}

/** A person's consent to be named by an agent through `X-AccessFlow-On-Behalf-Of` (#874). */
export interface ServiceAccountDelegation {
  id: string;
  service_account_user_id: string;
  service_account_email: string;
  principal_user_id: string;
  principal_email: string;
  granted_by: string;
  created_at: string;
  expires_at?: string | null;
  revoked_at?: string | null;
  status: ServiceAccountDelegationStatus;
}

export interface GrantDelegatedPrincipalInput {
  principal_user_id: string;
  expires_at?: string | null;
}

export interface McpToolCatalog {
  tools: string[];
}

// System SMTP configuration (per-org global SMTP for invitations + email fallback)
export interface SystemSmtpConfig {
  organization_id: string;
  host: string;
  port: number;
  username: string | null;
  smtp_password: string | null;
  tls: boolean;
  from_address: string;
  from_name: string | null;
  updated_at: string;
}

export interface UpdateSystemSmtpInput {
  host: string;
  port: number;
  username?: string | null;
  smtp_password?: string | null;
  tls: boolean;
  from_address: string;
  from_name?: string | null;
}

export interface TestSystemSmtpInput {
  to?: string | null;
  host?: string | null;
  port?: number | null;
  username?: string | null;
  smtp_password?: string | null;
  tls?: boolean | null;
  from_address?: string | null;
  from_name?: string | null;
}

// User invitations
export type InvitationStatus = 'PENDING' | 'ACCEPTED' | 'REVOKED' | 'EXPIRED';

export interface UserInvitation {
  id: string;
  organization_id: string;
  email: string;
  display_name: string | null;
  /** System role enum name, or null when the invitation targets a custom role (AF-522). */
  role: Role | null;
  role_id: string | null;
  role_name: string | null;
  /** The invited groups that still exist, by name (#1491). */
  groups: { id: string; name: string }[];
  /** Worked out by the server: a pending invitation past `expires_at` reads `EXPIRED`. */
  status: InvitationStatus;
  expires_at: string;
  accepted_at: string | null;
  revoked_at: string | null;
  invited_by_user_id: string;
  created_at: string;
}

export type UserInvitationPage = PageEnvelope<UserInvitation>;

export interface InviteUserInput {
  email: string;
  display_name?: string | null;
  role_id: string;
  /** Needs GROUP_MANAGE; at most 20 (#1491). */
  group_ids?: string[];
}

export type BulkInvitationAction = 'RESEND' | 'REVOKE';

export type BulkInvitationActionStatus = 'SUCCESS' | 'NOT_FOUND' | 'INVALID_STATE' | 'FAILED';

export interface BulkInvitationActionInput {
  /** 1–100 ids. */
  invitation_ids: string[];
  action: BulkInvitationAction;
}

export interface BulkInvitationActionResult {
  invitation_id: string;
  status: BulkInvitationActionStatus;
  error_code?: string;
  /** Why the row was refused, in the caller's language; absent on success. */
  error?: string;
}

export interface BulkInvitationActionResponse {
  results: BulkInvitationActionResult[];
}

export interface BulkInviteRowInput {
  email: string;
  display_name?: string;
  /** Replaces the role of the batch. */
  role_id?: string;
  /** Replaces the groups of the batch. */
  group_ids?: string[];
}

export interface BulkInviteInput {
  role_id: string;
  /** Needs GROUP_MANAGE; at most 20. */
  group_ids?: string[];
  /** 1–100 rows. */
  invitations: BulkInviteRowInput[];
}

export type BulkInviteRowStatus =
  | 'INVITED'
  | 'ALREADY_MEMBER'
  | 'ALREADY_INVITED'
  | 'INVALID'
  | 'FAILED';

/** The answer to one row. Rows are matched by position, not by email. */
export interface BulkInviteRowResult {
  email?: string;
  status: BulkInviteRowStatus;
  invitation_id?: string;
  error_code?: string;
  /** Why nobody was invited, in the caller's language; absent for `INVITED`. */
  error?: string;
}

export interface BulkInviteResponse {
  results: BulkInviteRowResult[];
}

export interface InvitationPreview {
  email: string;
  display_name: string | null;
  /** Role NAME — a system role or a custom role's name (AF-522). */
  role: string;
  organization_name: string;
  expires_at: string;
}

export interface AcceptInvitationInput {
  password: string;
  display_name?: string | null;
}

export interface PasswordResetPreview {
  email: string;
  expires_at: string;
}

export interface ResetPasswordInput {
  password: string;
}

// Admin AI analysis statistics — GET /api/v1/admin/ai-analyses/stats
export interface AiAnalysisRiskScorePoint {
  date: string;
  success_avg_risk_score: number | null;
  total_count: number;
  success_count: number;
}

export interface AiAnalysisIssueCategory {
  category: string;
  count: number;
}

export interface AiAnalysisTopSubmitter {
  user_id: string;
  email: string;
  display_name: string | null;
  count: number;
}

export interface AiAnalysisModelStat {
  provider: AiProvider;
  model: string;
  analysis_count: number;
  total_prompt_tokens: number;
  total_completion_tokens: number;
  avg_latency_ms: number | null;
  avg_risk_score: number | null;
}

export interface AiAnalysisStats {
  risk_score_over_time: AiAnalysisRiskScorePoint[];
  top_issue_categories: AiAnalysisIssueCategory[];
  top_submitters: AiAnalysisTopSubmitter[];
  per_model_stats: AiAnalysisModelStat[];
}

export interface AiAnalysisStatsFilters {
  from?: string;
  to?: string;
  datasource_id?: string;
}

// ── Behavioural anomaly detection (AF-383) ───────────────────────────────────
export type BehaviorAnomalyStatus = 'OPEN' | 'ACKNOWLEDGED' | 'DISMISSED';

export interface BehaviorAnomaly {
  id: string;
  user_id: string;
  user_display_name: string | null;
  user_email: string | null;
  datasource_id: string;
  datasource_name: string | null;
  feature: string;
  score: number;
  observed_value: number;
  baseline_mean: number;
  baseline_stddev: number;
  detail: Record<string, unknown>;
  ai_summary: string | null;
  status: BehaviorAnomalyStatus;
  detected_at: string;
  acknowledged_by: string | null;
  acknowledged_at: string | null;
  window_start: string;
  window_end: string;
}

export type AnomalyPage = PageEnvelope<BehaviorAnomaly>;

export interface AnomalyListFilters {
  page?: number;
  size?: number;
  status?: BehaviorAnomalyStatus;
  user_id?: string;
  datasource_id?: string;
  feature?: string;
  from?: string;
  to?: string;
}

// The badge endpoint returns camelCase keys (openCount / maxScore), unlike the
// snake_case anomaly resource — matched verbatim to the wire format here.
export interface AnomalyBadge {
  openCount: number;
  maxScore: number;
}

// ── Break-glass / emergency access (AF-385) ──────────────────────────────────
export type BreakGlassEventStatus = 'PENDING_REVIEW' | 'REVIEWED';

export interface BreakGlassEvent {
  id: string;
  /** Exactly one of query_request_id / api_request_id / deployment_request_id is set. */
  query_request_id: string | null;
  api_request_id: string | null;
  deployment_request_id: string | null;
  datasource_id: string | null;
  datasource_name: string | null;
  connector_id: string | null;
  pipeline_id: string | null;
  submitted_by_user_id: string;
  /** The human an agent broke glass for (#874); never allowed to acknowledge (#1129). */
  on_behalf_of_user_id?: string | null;
  submitted_by_display_name: string | null;
  submitted_by_email: string | null;
  sql_text: string | null;
  execution_status: QueryStatus | null;
  justification: string;
  status: BreakGlassEventStatus;
  reviewed_by_user_id: string | null;
  reviewed_by_display_name: string | null;
  review_comment: string | null;
  reviewed_at: string | null;
  /** SQL review findings recorded for the emergency query (#864); empty for non-query targets. */
  sql_review_findings?: SqlReviewFinding[];
  created_at: string;
}

export type BreakGlassEventPage = PageEnvelope<BreakGlassEvent>;

export interface BreakGlassListFilters {
  page?: number;
  size?: number;
  status?: BreakGlassEventStatus;
  datasource_id?: string;
  user_id?: string;
  from?: string;
  to?: string;
}

export interface BreakGlassEligibilityItem {
  datasource_id: string;
  expires_at: string | null;
}

export interface BreakGlassEligibilityResponse {
  eligible_datasources: BreakGlassEligibilityItem[];
}

export interface BreakGlassSubmitInput {
  datasource_id: string;
  sql: string;
  justification: string;
}

export interface BreakGlassExecuteResponse {
  id: string;
  event_id: string;
  status: QueryStatus;
  rows_affected: number | null;
  duration_ms: number | null;
}

// ── Datasource health dashboard (AF-365) ─────────────────────────────────────
export interface DatasourceHealth {
  datasource_id: string;
  datasource_name: string;
  db_type: DbType;
  active: boolean;
  // Live HikariCP pool gauges; null when no pool is currently cached for the datasource.
  pool_active: number | null;
  pool_idle: number | null;
  pool_waiting: number | null;
  pool_total: number | null;
  pool_max: number | null;
  queries_last_24h: number;
  // Execution-time percentiles (ms); null when no executed query carried a duration in the window.
  execution_ms_p50: number | null;
  execution_ms_p95: number | null;
  errors_last_24h: number;
  // Per-endpoint read-replica health on this node (AF-457); empty when no replicas configured.
  replicas: ReplicaHealth[];
}

export interface ReplicaHealth {
  endpoint_id: string;
  label: string;
  healthy: boolean;
  pool_active: number | null;
  pool_total: number | null;
}

export type DatasourceHealthPage = PageEnvelope<DatasourceHealth>;

// ── User groups (AF-353) ─────────────────────────────────────────────────────
export type GroupMembershipSource = 'MANUAL' | 'IDP' | 'SCIM';

export interface UserGroup {
  id: string;
  organization_id: string;
  name: string;
  description: string | null;
  member_count: number;
  /** Every newly created person joins the group once, at creation (#1490). */
  default_for_new_users: boolean;
  created_at: string;
  updated_at: string;
}

/** One row of GET /api/v1/admin/groups/options: what a group select needs, without the members. */
export type UserGroupOption = Pick<UserGroup, 'id' | 'name'>;

export type UserGroupPage = PageEnvelope<UserGroup>;

export interface CreateUserGroupInput {
  name: string;
  description?: string | null;
  default_for_new_users?: boolean;
}

export interface UpdateUserGroupInput {
  name?: string;
  /** An empty string clears it. Not nullable: the server reads null as "unchanged". */
  description?: string;
  default_for_new_users?: boolean;
}

export interface UserGroupMember {
  user_id: string;
  group_id: string;
  email: string;
  display_name: string | null;
  source: GroupMembershipSource;
  joined_at: string;
  /** Absent = a person (#875). */
  principal_type?: PrincipalType;
}

// ── Datasource reviewers (AF-353) ────────────────────────────────────────────
export interface DatasourceReviewer {
  id: string;
  datasource_id: string;
  user_id: string | null;
  user_email: string | null;
  user_display_name: string | null;
  group_id: string | null;
  group_name: string | null;
  created_by: string;
  created_at: string;
}

export interface CreateDatasourceReviewerInput {
  userId?: string;
  groupId?: string;
}

// ── Query templates (AF-364) ─────────────────────────────────────────────────
export type QueryTemplateVisibility = 'PRIVATE' | 'TEAM';

export interface QueryTemplate {
  id: string;
  organization_id: string;
  owner_id: string;
  owner_display_name: string | null;
  datasource_id: string | null;
  name: string;
  body: string;
  description: string | null;
  tags: string[];
  visibility: QueryTemplateVisibility;
  editable: boolean;
  created_at: string;
  updated_at: string;
}

export type QueryTemplatePage = PageEnvelope<QueryTemplate>;

export interface QueryTemplateFilters {
  page?: number;
  size?: number;
  datasourceId?: string;
  tag?: string;
  visibility?: QueryTemplateVisibility;
  q?: string;
}

export interface CreateQueryTemplateInput {
  name: string;
  body: string;
  description?: string | null;
  tags?: string[];
  datasource_id?: string | null;
  visibility: QueryTemplateVisibility;
}

export interface UpdateQueryTemplateInput {
  name: string;
  body: string;
  description?: string | null;
  tags?: string[];
  datasource_id?: string | null;
  visibility: QueryTemplateVisibility;
}

// ── Query template versions (AF-442) ─────────────────────────────────────────
export type QueryTemplateChangeType = 'CREATED' | 'UPDATED' | 'RESTORED';

export interface QueryTemplateVersion {
  id: string;
  template_id: string;
  version_number: number;
  datasource_id: string | null;
  name: string;
  body: string;
  description: string | null;
  tags: string[];
  visibility: QueryTemplateVisibility;
  change_type: QueryTemplateChangeType;
  author_id: string | null;
  author_display_name: string | null;
  created_at: string;
}

export type QueryTemplateVersionPage = PageEnvelope<QueryTemplateVersion>;

// ── API call templates (#978) ────────────────────────────────────────────────
export type ApiCallTemplateVisibility = 'PRIVATE' | 'TEAM';

export type ApiCallTemplateChangeType = 'CREATED' | 'UPDATED' | 'RESTORED';

/** What a template stores. The backend omits null fields, so every nullable one is optional. */
export interface ApiCallTemplateContent {
  connector_id?: string | null;
  name: string;
  description?: string | null;
  tags: string[];
  visibility: ApiCallTemplateVisibility;
  operation_id?: string | null;
  verb: string;
  request_path: string;
  request_headers?: Record<string, string> | null;
  query_params?: Record<string, string> | null;
  body_type?: ApiBodyType | null;
  request_content_type?: string | null;
  request_body?: string | null;
  form_fields?: ApiFormField[] | null;
  binary_filename?: string | null;
}

export interface ApiCallTemplate extends ApiCallTemplateContent {
  id: string;
  organization_id: string;
  owner_id: string;
  owner_display_name?: string | null;
  version_number: number;
  /** True when the caller owns the template. */
  editable: boolean;
  created_at: string;
  updated_at: string;
}

export type ApiCallTemplatePage = PageEnvelope<ApiCallTemplate>;

export interface ApiCallTemplateFilters {
  page?: number;
  size?: number;
  connectorId?: string;
  tag?: string;
  visibility?: ApiCallTemplateVisibility;
  q?: string;
}

/** Body of POST and PUT. The server refuses any other field, `variable_overrides` included. */
export type ApiCallTemplateInput = ApiCallTemplateContent;

export interface ApiCallTemplateVersion extends ApiCallTemplateContent {
  id: string;
  template_id: string;
  version_number: number;
  change_type: ApiCallTemplateChangeType;
  author_id?: string | null;
  author_display_name?: string | null;
  created_at: string;
}

export type ApiCallTemplateVersionPage = PageEnvelope<ApiCallTemplateVersion>;

// --- AF-441 collaboration comments ---

export type CommentStatus = 'OPEN' | 'RESOLVED';

export interface CommentUserRef {
  id: string;
  display_name: string;
  email: string;
}

export interface QueryComment {
  id: string;
  query_request_id: string;
  parent_comment_id: string | null;
  author: CommentUserRef;
  anchor_start_line: number;
  anchor_end_line: number;
  anchor_snapshot: string | null;
  body: string;
  status: CommentStatus;
  resolved_by: CommentUserRef | null;
  resolved_at: string | null;
  created_at: string;
  updated_at: string;
}

export interface QueryCommentThread {
  root: QueryComment;
  replies: QueryComment[];
}

export interface CreateCommentInput {
  anchor_start_line: number;
  anchor_end_line: number;
  anchor_snapshot?: string | null;
  body: string;
}

// ----- Personalized dashboard (AF-498) -----

export interface DashboardStatusCount {
  status: QueryStatus;
  count: number;
}

export interface DashboardRecentQuery {
  id: string;
  datasource_id: string;
  datasource_name: string | null;
  query_type: QueryType;
  status: QueryStatus;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  ai_failed: boolean;
  created_at: string;
}

export interface DashboardPendingApproval {
  query_request_id: string;
  datasource_id: string;
  datasource_name: string | null;
  submitted_by_email: string | null;
  query_type: QueryType;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  current_stage: number;
  created_at: string;
}

export interface DashboardRecentApiRequest {
  id: string;
  connector_id: string;
  connector_name: string | null;
  verb: string;
  request_path: string;
  write: boolean;
  status: QueryStatus;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  created_at: string;
}

export interface DashboardPendingApiApproval {
  api_request_id: string;
  connector_id: string;
  connector_name: string | null;
  submitted_by_user_id: string;
  verb: string;
  request_path: string;
  write: boolean;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  current_stage: number;
  created_at: string;
}

export interface DashboardRecentDeployment {
  id: string;
  pipeline_id: string;
  pipeline_name: string | null;
  environment_id: string;
  environment_name: string | null;
  version: string;
  status: QueryStatus;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  outcome: DeploymentOutcome | null;
  created_at: string;
}

export interface DashboardPendingDeploymentApproval {
  deployment_request_id: string;
  pipeline_id: string;
  pipeline_name: string | null;
  environment_id: string;
  environment_name: string | null;
  submitted_by_user_id: string;
  version: string;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  current_stage: number;
  created_at: string;
}

export interface DashboardSummary {
  pending_approvals_count: number;
  open_queries_count: number;
  open_anomalies_count: number;
  open_suggestions_count: number;
  open_api_requests_count: number;
  pending_api_approvals_count: number;
  open_deployments_count: number;
  pending_deployment_approvals_count: number;
  status_counts: DashboardStatusCount[];
  recent_queries: DashboardRecentQuery[];
  recent_pending_approvals: DashboardPendingApproval[];
  recent_api_requests: DashboardRecentApiRequest[];
  recent_pending_api_approvals: DashboardPendingApiApproval[];
  recent_deployments: DashboardRecentDeployment[];
  recent_pending_deployment_approvals: DashboardPendingDeploymentApproval[];
}

export interface DashboardStatusBucket {
  date: string;
  status: QueryStatus;
  count: number;
}

export interface DashboardRiskBucket {
  date: string;
  risk_level: RiskLevel;
  count: number;
}

export interface MyQueryTrends {
  status_by_day: DashboardStatusBucket[];
  risk_by_day: DashboardRiskBucket[];
}

export interface MyApiRequestTrends {
  status_by_day: DashboardStatusBucket[];
  risk_by_day: DashboardRiskBucket[];
}

export interface MyQueryTrendsFilters {
  from?: string;
  to?: string;
}

export interface DashboardSuggestion {
  id: string;
  ai_analysis_id: string;
  index: number;
  query_request_id: string;
  datasource_id: string;
  datasource_name: string | null;
  db_type: DbType;
  risk_level: RiskLevel;
  type: OptimizationType;
  title: string;
  rationale: string;
  sql: string;
  analyzed_at: string;
}

export interface DashboardSuggestions {
  suggestions: DashboardSuggestion[];
}

export interface DigestSubscription {
  enabled: boolean;
  last_sent_at: string | null;
}

export interface MyAnomalyFilters {
  page?: number;
  size?: number;
  status?: BehaviorAnomalyStatus;
}

// --- Access recertification / attestation campaigns (AF-384) ---

export type AttestationCampaignStatus = 'SCHEDULED' | 'OPEN' | 'CLOSED' | 'CANCELLED';

export type AttestationCampaignScope =
  | 'ORGANIZATION'
  | 'DATASOURCE'
  /** One API connector's user grants (#1328). */
  | 'CONNECTOR'
  /** Every active API connector's user grants (#1328). */
  | 'ORGANIZATION_CONNECTORS';

export type AttestationItemDecision = 'PENDING' | 'CERTIFIED' | 'REVOKED';

export type AttestationItemCloseReason = 'REVIEWER' | 'AUTO_DEFAULT_KEEP' | 'AUTO_DEFAULT_REVOKE';

export type AttestationPendingDefault = 'KEEP' | 'REVOKE';

export interface AttestationCampaign {
  id: string;
  name: string;
  description: string | null;
  scope: AttestationCampaignScope;
  datasource_id: string | null;
  datasource_name: string | null;
  /** Set only on a CONNECTOR campaign (#1328). */
  connector_id?: string | null;
  connector_name?: string | null;
  status: AttestationCampaignStatus;
  pending_default: AttestationPendingDefault;
  scheduled_open_at: string;
  due_at: string;
  opened_at: string | null;
  closed_at: string | null;
  total_items: number;
  pending_items: number;
  certified_items: number;
  revoked_items: number;
  created_by: string;
  created_at: string;
}

export type AttestationCampaignPage = PageEnvelope<AttestationCampaign>;

export interface AttestationItem {
  id: string;
  campaign_id: string;
  permission_id: string;
  /** An item attests a datasource grant or an API connector grant, never both (#1328). */
  datasource_id: string | null;
  datasource_name: string | null;
  connector_id: string | null;
  connector_name: string | null;
  subject_user_id: string;
  subject_user_email: string;
  subject_user_display_name: string;
  /** Resolved at read time (#875); null when the subject no longer exists. */
  subject_principal_type?: PrincipalType | null;
  /** The owning person of a service-account subject (#875); null otherwise. */
  subject_owner_email?: string | null;
  subject_owner_display_name?: string | null;
  can_read: boolean;
  can_write: boolean;
  can_ddl: boolean;
  can_break_glass: boolean;
  /** Connector items only; always false on datasource items. */
  can_override_variables: boolean;
  /** The connector grant's operation allow-list at campaign open; empty = every operation. */
  allowed_operations: string[];
  /**
   * Operations the connector grant still allows that the governed catalog no longer had when the
   * campaign opened (#1328). Frozen with the snapshot; empty when nothing was removed or the
   * connector had no schema.
   */
  removed_operations: string[];
  permission_expires_at: string | null;
  permission_created_at: string;
  /**
   * Row-limit evidence (#1084): the reviewed grant's own `row_limit_override`, the cap enforcement
   * applied to the subject at campaign open, and what set it — `grant`, `group:<name>`,
   * `datasource_cap` or `global_ceiling` — or `no_live_grant` (with a null effective limit) when the
   * subject had no unexpired grant. The last two are null on items snapshotted before this evidence
   * existed.
   */
  row_limit_override: number | null;
  effective_row_limit: number | null;
  row_limit_source: string | null;
  /**
   * Least-privilege evidence captured at campaign open (#625). All five are null together when no
   * usage summary existed then — which is "no data", not "never used". Render the two differently:
   * a missing measurement must not read as an argument for revoking the grant.
   */
  usage_last_used_at: string | null;
  usage_count: number | null;
  usage_granted_target_count: number | null;
  usage_used_target_count: number | null;
  usage_recommendation: GrantUsageRecommendation | null;
  decision: AttestationItemDecision;
  close_reason: AttestationItemCloseReason | null;
  decided_by: string | null;
  decided_at: string | null;
  decision_comment: string | null;
  created_at: string;
}

export type AttestationItemPage = PageEnvelope<AttestationItem>;

export interface CreateAttestationCampaignRequest {
  name: string;
  description?: string | null;
  scope: AttestationCampaignScope;
  datasource_id?: string | null;
  connector_id?: string | null;
  pending_default?: AttestationPendingDefault | null;
  scheduled_open_at: string;
  due_at: string;
}

export interface AttestationDecisionResponse {
  item_id: string;
  decision: AttestationItemDecision;
  was_idempotent_replay: boolean;
}

export type AttestationBulkRowStatus = 'SUCCESS' | 'FORBIDDEN' | 'INVALID_STATE' | 'NOT_FOUND';

export interface AttestationBulkRow {
  item_id: string;
  status: AttestationBulkRowStatus;
  decision: AttestationItemDecision | null;
  was_idempotent_replay: boolean;
  error_code: string | null;
  error_message: string | null;
}

export interface BulkAttestationDecisionRequest {
  item_ids: string[];
  decision: Extract<AttestationItemDecision, 'CERTIFIED' | 'REVOKED'>;
  comment?: string | null;
}

export interface BulkAttestationDecisionResponse {
  results: AttestationBulkRow[];
}

// ── API Access Governance (AF-500) ──────────────────────────────────────────

export type ApiProtocol = 'REST' | 'SOAP' | 'GRAPHQL' | 'GRPC';
export type ApiAuthMethod =
  | 'NONE'
  | 'API_KEY'
  | 'BEARER_TOKEN'
  | 'BASIC'
  | 'OAUTH2_CLIENT_CREDENTIALS'
  | 'CUSTOM_HEADER'
  | 'MTLS';
export type ApiSchemaType =
  | 'OPENAPI'
  | 'WSDL'
  | 'GRAPHQL_SDL'
  | 'GRPC_PROTO'
  | 'POSTMAN_COLLECTION';
export type Oauth2GrantType = 'CLIENT_CREDENTIALS' | 'REFRESH_TOKEN' | 'PASSWORD';
export type Oauth2ClientAuth = 'CLIENT_SECRET_BASIC' | 'CLIENT_SECRET_POST';
export type ApiBodyType = 'NONE' | 'RAW' | 'FORM_DATA' | 'FORM_URLENCODED' | 'BINARY';

export interface ApiFormField {
  key: string;
  type: 'TEXT' | 'FILE';
  value: string;
  filename?: string | null;
  content_type?: string | null;
}

export type ApiConnectorHealthStatus = 'UNKNOWN' | 'HEALTHY' | 'UNHEALTHY';

export interface ApiConnector {
  id: string;
  name: string;
  protocol: ApiProtocol;
  base_url: string;
  default_headers: Record<string, string>;
  trace_header_mapping: Record<string, string>;
  timeout_ms: number;
  tls_verify: boolean;
  auth_method: ApiAuthMethod;
  has_credentials: boolean;
  oauth2_token_uri: string | null;
  oauth2_client_id: string | null;
  oauth2_scopes: string | null;
  oauth2_audience: string | null;
  oauth2_username: string | null;
  oauth2_grant_type: Oauth2GrantType;
  oauth2_client_auth: Oauth2ClientAuth;
  oauth2_client_secret_configured: boolean;
  oauth2_refresh_token_configured: boolean;
  oauth2_password_configured: boolean;
  review_plan_id: string | null;
  ai_analysis_enabled: boolean;
  ai_config_id: string | null;
  text_to_api_enabled: boolean;
  require_review_reads: boolean;
  require_review_writes: boolean;
  max_response_bytes: number;
  active: boolean;
  schema_present: boolean;
  /** Scheduled-health opt-in; absent/null = not monitored. */
  health_check_interval_minutes?: number | null;
  last_probe_status?: ApiConnectorHealthStatus;
  last_probe_at?: string | null;
  /** Rate limits and budget (#971); absent/null = unlimited. Money is in micro-units. */
  calls_per_minute?: number | null;
  calls_per_day?: number | null;
  per_user_share_percent?: number | null;
  cost_per_call_micros?: number | null;
  monthly_budget_micros?: number | null;
  /** mTLS client material (#1017) — only the certificate summary is ever returned. */
  mtls_configured: boolean;
  mtls_cert_subject?: string | null;
  mtls_cert_fingerprint_sha256?: string | null;
  mtls_cert_not_after?: string | null;
  /** Credential age (#1019): when the stored secrets last changed, and whether they are past the max age. */
  credentials_rotated_at?: string | null;
  credentials_stale: boolean;
  /** Pagination for read operations without their own config (#980); absent when unset. */
  pagination_defaults?: ApiPaginationConfig | null;
  created_at: string;
}

export interface ApiConnectorPage {
  content: ApiConnector[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

export interface CreateApiConnectorInput {
  name: string;
  protocol: ApiProtocol;
  base_url: string;
  default_headers?: Record<string, string>;
  trace_header_mapping?: Record<string, string>;
  timeout_ms?: number;
  tls_verify?: boolean;
  auth_method?: ApiAuthMethod;
  credentials?: Record<string, string>;
  oauth2_token_uri?: string | null;
  oauth2_client_id?: string | null;
  oauth2_client_secret?: string | null;
  oauth2_scopes?: string | null;
  oauth2_audience?: string | null;
  oauth2_refresh_token?: string | null;
  oauth2_username?: string | null;
  oauth2_password?: string | null;
  oauth2_grant_type?: Oauth2GrantType;
  oauth2_client_auth?: Oauth2ClientAuth;
  review_plan_id?: string | null;
  ai_analysis_enabled?: boolean;
  ai_config_id?: string | null;
  text_to_api_enabled?: boolean;
  require_review_reads?: boolean;
  require_review_writes?: boolean;
  max_response_bytes?: number;
  /** Scheduled-health opt-in (minutes, ≥ 1). On update, null means "unchanged". */
  health_check_interval_minutes?: number | null;
  /** Rate limits and budget (#971): on update an omitted field is unchanged, 0 clears it. */
  calls_per_minute?: number;
  calls_per_day?: number;
  per_user_share_percent?: number;
  cost_per_call_micros?: number;
  monthly_budget_micros?: number;
  /** PEM certificate + key (or a secret reference) for MTLS; send both or neither — blank clears. */
  mtls_client_cert_pem?: string;
  mtls_client_key?: string;
}

/** POST /api-connectors/{id}/rotate-credentials (#1019) — secret fields only; omitted = unchanged. */
export interface RotateApiConnectorCredentialsInput {
  credentials?: Record<string, string>;
  oauth2_client_secret?: string;
  oauth2_refresh_token?: string;
  oauth2_password?: string;
  mtls_client_cert_pem?: string;
  mtls_client_key?: string;
}

/** GET /api-connectors/{id}/usage (#973) — one UTC day of connector usage. */
export interface ApiConnectorUsageDay {
  date: string;
  calls: number;
  failed_calls: number;
  throttled_calls: number;
  spend_micros: number;
}

export interface ApiConnectorUsage {
  connector_id: string;
  month_start: string;
  month_to_date_spend_micros: number;
  monthly_budget_micros?: number | null;
  /** Null when the connector has no budget or no per-call price. */
  budget_used_percent?: number | null;
  cost_per_call_micros?: number | null;
  days: ApiConnectorUsageDay[];
}

export type ApiLimitKind = 'MINUTE' | 'DAY' | 'USER_MINUTE' | 'USER_DAY';

/** The 429 API_CONNECTOR_QUOTA_EXCEEDED ProblemDetail (#972) — its extra properties are camelCase. */
export interface ApiQuotaExceededBody {
  error: 'API_CONNECTOR_QUOTA_EXCEEDED';
  detail?: string;
  limitKind?: ApiLimitKind;
  retryAfterSeconds?: number;
  throttledUntil?: string;
  queuedForRetry?: boolean;
}

export type UpdateApiConnectorInput = Partial<CreateApiConnectorInput> & {
  active?: boolean;
  /** review_plan_id: null means "unchanged" on update — clearing goes through this flag. */
  clear_review_plan?: boolean;
  /** Turns scheduled health checks off and resets the connector to UNKNOWN. */
  clear_health_check?: boolean;
  /** Omitted = unchanged, `{}` clears the default. */
  pagination_defaults?: ApiPaginationConfig | Record<string, never>;
};

export interface ApiConnectionTestResult {
  success: boolean;
  message: string | null;
}

export interface ApiConnectorPermission {
  id: string;
  user_id: string;
  user_email: string | null;
  user_display_name: string | null;
  can_read: boolean;
  can_write: boolean;
  can_break_glass: boolean;
  can_override_variables: boolean;
  expires_at: string | null;
  allowed_operations: string[];
  restricted_response_fields: string[];
  created_at: string;
}

export interface GrantApiConnectorPermissionInput {
  user_id: string;
  can_read: boolean;
  can_write: boolean;
  can_break_glass: boolean;
  can_override_variables: boolean;
  expires_at?: string | null;
  allowed_operations?: string[];
  restricted_response_fields?: string[];
}

export interface UpdateApiConnectorPermissionInput {
  can_read: boolean;
  can_write: boolean;
  can_break_glass: boolean;
  can_override_variables: boolean;
  expires_at?: string | null;
  allowed_operations?: string[];
  restricted_response_fields?: string[];
}

export interface ApiConnectorGroupPermission {
  id: string;
  connector_id: string;
  group_id: string;
  group_name: string;
  member_count: number;
  can_read: boolean;
  can_write: boolean;
  can_break_glass: boolean;
  can_override_variables: boolean;
  expires_at: string | null;
  allowed_operations: string[];
  restricted_response_fields: string[];
  created_at: string;
}

export interface GrantApiConnectorGroupPermissionInput {
  group_id: string;
  can_read: boolean;
  can_write: boolean;
  can_break_glass: boolean;
  can_override_variables: boolean;
  expires_at?: string | null;
  allowed_operations?: string[];
  restricted_response_fields?: string[];
}

export type UpdateApiConnectorGroupPermissionInput = UpdateApiConnectorPermissionInput;

export interface ApiOperationFilter {
  include_paths?: string[];
  exclude_paths?: string[];
  include_verbs?: string[];
  exclude_verbs?: string[];
  include_operation_ids?: string[];
  exclude_operation_ids?: string[];
  include_tags?: string[];
  exclude_tags?: string[];
  exclude_deprecated?: boolean;
}

export interface ApiSchema {
  id: string;
  schema_type: ApiSchemaType;
  source_url: string | null;
  operation_count: number;
  total_operation_count: number;
  operation_filter: ApiOperationFilter | null;
  /** Auth type the uploaded document declared (Postman collections carry one); never a credential. */
  detected_auth_method: ApiAuthMethod | null;
  /** Scheduled-refresh opt-in; absent/null = never refreshed. */
  refresh_interval_minutes?: number | null;
  /** #1329: a refresh that only adds read operations accepts itself. */
  auto_accept_additions?: boolean;
  current_revision_id?: string | null;
  last_refresh_at?: string | null;
  last_refresh_error?: string | null;
  created_at: string;
}

export interface UploadApiSchemaInput {
  schema_type: ApiSchemaType;
  raw_content: string;
  source_url?: string | null;
  filter?: ApiOperationFilter | null;
  /** Only valid with source_url; absent/null = no scheduled refresh. */
  refresh_interval_minutes?: number | null;
}

// --- #893 / #894: schema refresh, drift findings, connector health ---

export type ApiDriftFindingKind =
  | 'OPERATION_ADDED'
  | 'OPERATION_REMOVED'
  | 'SHAPE_CHANGED'
  | 'DEPRECATED'
  | 'CLASSIFICATION_FLIPPED';
export type ApiDriftFindingStatus = 'OPEN' | 'ACCEPTED' | 'DISMISSED';

export interface ApiSchemaRevision {
  id: string;
  schema_id: string;
  content_hash: string;
  operation_count: number;
  fetched_at: string;
  last_seen_at: string;
  accepted_at?: string | null;
  accepted_by?: string | null;
  /** #1329: accepted by the schema's auto-accept opt-in, with no admin. */
  auto_accepted?: boolean;
}

export interface ApiDriftFinding {
  id: string;
  schema_id: string;
  revision_id: string;
  kind: ApiDriftFindingKind;
  operation_id: string;
  /** Absent for OPERATION_ADDED. */
  before?: ApiOperation | null;
  /** Absent for OPERATION_REMOVED. */
  after?: ApiOperation | null;
  affected_grant_count: number;
  affected_user_grant_ids?: string[] | null;
  affected_group_grant_ids?: string[] | null;
  status: ApiDriftFindingStatus;
  created_at: string;
  resolved_at?: string | null;
  resolved_by?: string | null;
}

export interface ApiSchemaRefreshResult {
  /** Absent when the fetched document was unchanged. */
  revision_id?: string | null;
  finding_count: number;
  unchanged: boolean;
  /** #1329: the schema's auto-accept opt-in made this revision the governed catalog. */
  auto_accepted?: boolean;
}

export interface ApiConnectorHealthCheck {
  checked_at: string;
  success: boolean;
  message?: string | null;
  duration_ms: number;
}

export interface ApiConnectorHealth {
  status: ApiConnectorHealthStatus;
  last_probe_at?: string | null;
  consecutive_failures: number;
  health_check_interval_minutes?: number | null;
  /** The 20 newest probes, newest first. */
  recent_checks: ApiConnectorHealthCheck[];
}

export interface ApiOperation {
  operation_id: string;
  verb: string;
  path: string;
  summary: string | null;
  write: boolean;
  tags?: string[] | null;
  deprecated?: boolean | null;
  /** The pagination config that applies when this operation runs (#980); absent when none does. */
  pagination?: ApiPaginationConfig | null;
  pagination_source?: ApiPaginationSource | null;
}

export interface ApiSchemaFilterPreview {
  total_count: number;
  kept_count: number;
  excluded: ApiOperation[];
}

// --- AF-518: API connector masking & classification ---

// --- Paginated fetch (#980) ---

export type ApiPaginationStrategy = 'CURSOR' | 'OFFSET' | 'LINK_HEADER';

/** Which config applies to an operation: its own, the connector default, or none. */
export type ApiPaginationSource = 'OPERATION' | 'CONNECTOR' | 'NONE';

/** How an operation's pages follow each other. Fields the strategy does not use are absent. */
export interface ApiPaginationConfig {
  strategy: ApiPaginationStrategy;
  cursor_path?: string | null;
  cursor_param?: string | null;
  offset_param?: string | null;
  limit_param?: string | null;
  page_size?: number | null;
  items_path?: string | null;
  max_pages?: number | null;
}

export interface ResolvedApiPagination {
  operation_id: string;
  source: ApiPaginationSource;
  config?: ApiPaginationConfig | null;
}

export interface ApiOperationPagination {
  id: string;
  operation_id: string;
  config: ApiPaginationConfig;
  /** The operation is no longer in the connector's catalog. */
  orphaned: boolean;
  created_at: string;
  updated_at: string;
}

/** Why a paginated fetch stopped asking for more pages (#980). */
export type ApiPaginationStopReason =
  | 'END'
  | 'MAX_PAGES'
  | 'BYTE_CAP'
  | 'RATE_LIMIT'
  | 'UPSTREAM_ERROR'
  | 'TIME_LIMIT';

export type ApiMaskingMatcherType = 'SCHEMA_FIELD' | 'JSON_PATH' | 'XML_PATH' | 'REGEX';

export interface ApiConnectorMaskingPolicy {
  id: string;
  connector_id: string;
  matcher_type: ApiMaskingMatcherType;
  operation_id: string | null;
  field_ref: string;
  strategy: MaskingStrategy;
  strategy_params: Record<string, string>;
  reveal_to_roles: string[];
  reveal_to_group_ids: string[];
  reveal_to_user_ids: string[];
  enabled: boolean;
  created_at: string;
  updated_at: string;
}

export interface CreateApiConnectorMaskingPolicyInput {
  matcher_type: ApiMaskingMatcherType;
  operation_id?: string | null;
  field_ref: string;
  strategy: MaskingStrategy;
  strategy_params?: Record<string, string>;
  reveal_to_roles?: string[];
  reveal_to_group_ids?: string[];
  reveal_to_user_ids?: string[];
  enabled?: boolean;
}

export type UpdateApiConnectorMaskingPolicyInput = CreateApiConnectorMaskingPolicyInput;

export interface ApiConnectorClassificationTag {
  id: string;
  connector_id: string;
  operation_id: string | null;
  field_ref: string;
  matcher_type: ApiMaskingMatcherType;
  classification: DataClassification;
  note: string | null;
  created_at: string;
  updated_at: string;
}

export interface CreateApiConnectorClassificationTagInput {
  matcher_type: ApiMaskingMatcherType;
  operation_id?: string | null;
  field_ref: string;
  classifications: DataClassification[];
  note?: string;
  apply_masking?: boolean;
}

export interface ApiConnectorClassificationMaskingSuggestion {
  matcher_type: ApiMaskingMatcherType;
  operation_id: string | null;
  field_ref: string;
  classification: DataClassification;
  suggested_strategy: MaskingStrategy;
  suggested_params: Record<string, string>;
  already_applied: boolean;
}

export interface ApiConnectorClassificationDerivation {
  suggested_review_posture: ClassificationReviewPosture;
  masking_suggestions: ApiConnectorClassificationMaskingSuggestion[];
}

// --- AF-613: API connector dynamic variables ---

export type ApiVariableKind =
  | 'CONSTANT'
  | 'UUID'
  | 'TIMESTAMP'
  | 'EPOCH_MILLIS'
  | 'RANDOM_HEX'
  | 'HASH'
  | 'HMAC'
  | 'ENCODE';

export type ApiVariableAlgorithm = 'HMAC_SHA256' | 'HMAC_SHA512' | 'SHA256' | 'MD5';

export type ApiVariableEncoding = 'HEX' | 'BASE64' | 'BASE64URL';

/** Admin view. The stored secret is never returned — only `has_secret`. */
export interface ApiConnectorVariable {
  id: string;
  connector_id: string;
  name: string;
  kind: ApiVariableKind;
  expression: string | null;
  algorithm: ApiVariableAlgorithm | null;
  encoding: ApiVariableEncoding | null;
  has_secret: boolean;
  target: string | null;
  overridable: boolean;
  description: string | null;
  sort_order: number;
  created_at: string;
  updated_at: string;
}

export interface CreateApiConnectorVariableInput {
  name: string;
  kind: ApiVariableKind;
  expression?: string | null;
  algorithm?: ApiVariableAlgorithm | null;
  encoding?: ApiVariableEncoding | null;
  /** Write-only. Omit on update to leave the stored secret unchanged. */
  secret?: string | null;
  target?: string | null;
  overridable?: boolean;
  description?: string | null;
  sort_order?: number | null;
}

export interface UpdateApiConnectorVariableInput extends CreateApiConnectorVariableInput {
  /** Explicitly removes the stored secret; `secret: undefined` alone leaves it in place. */
  clear_secret?: boolean;
}

/** The submitter-visible projection: no expression, algorithm, encoding or secret. */
export interface ApiConnectorVariableSummary {
  name: string;
  kind: ApiVariableKind;
  description: string | null;
  overridable: boolean;
}

export interface ApiReviewDecision {
  id: string;
  reviewer_id: string;
  /** Who decided (#1360); absent when the user no longer resolves. */
  reviewer?: ReviewerRef | null;
  /** The delegator whose authority the reviewer acted under (#622); absent otherwise. */
  on_behalf_of?: ReviewerRef | null;
  decision: 'APPROVED' | 'REJECTED' | 'REQUESTED_CHANGES';
  comment: string | null;
  stage: number;
  decided_at: string;
}

export interface ApiRequest {
  id: string;
  connector_id: string;
  connector_name: string | null;
  submitted_by: string;
  submitted_by_email: string | null;
  /** The human an API-key submitter acted for (#874); null for a human submission. */
  on_behalf_of_user_id?: string | null;
  on_behalf_of_email?: string | null;
  operation_id: string | null;
  verb: string;
  request_path: string;
  write: boolean;
  status: QueryStatus;
  submission_reason: SubmissionReason;
  justification: string | null;
  ai_analysis_id: string | null;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  ai_summary: string | null;
  /** AF-613: the submitter-supplied variable overrides, so a reviewer sees what will execute. */
  variable_overrides: Record<string, string>;
  body_type: ApiBodyType | null;
  scheduled_for: string | null;
  trace_id: string | null;
  span_id: string | null;
  response_status_code: number | null;
  response_duration_ms: number | null;
  response_bytes: number | null;
  response_truncated: boolean;
  response_snapshot: string | null;
  response_snapshot_preview_truncated: boolean;
  response_content_type: string | null;
  error_message: string | null;
  /** Set while a rate limit holds an APPROVED request queued for retry (#972). */
  throttled_until?: string | null;
  throttle_count?: number;
  /** The call's attributed cost in micro-units (#973); null when the connector has no price. */
  cost_micros?: number | null;
  /** Approval progress (#1360); present only on the detail of a request in review. */
  review_progress?: ReviewProgress | null;
  /** Detail endpoint only: when the submitter may next nudge (#1455); sent only to them, only in review. */
  nudge_available_at?: string | null;
  /** Recurring series (#979): the first four are on the series, the last on each occurrence. */
  recurrence_rule?: string | null;
  recurrence_until?: string | null;
  recurrence_next_run_at?: string | null;
  recurrence_halted_reason?: string | null;
  recurring_parent_id?: string | null;
  /** Paginated fetch (#980); both absent for a single call. */
  pages_fetched?: number | null;
  pagination_stop_reason?: ApiPaginationStopReason | null;
  /** The declined request this one replaces (#1456); absent when none. */
  resubmission_of_id?: string | null;
  /** Detail endpoint only: the same with its status, and the newest request that replaces this one. */
  resubmission_of?: ResubmissionSource | null;
  resubmitted_as_id?: string | null;
  created_at: string;
  decisions: ApiReviewDecision[];
}

/** POST /api-requests/{id}/replay (#886): the new request plus the overrides that were dropped. */
export interface ApiRequestReplayResponse extends ApiRequest {
  dropped_variable_override_count: number;
}

export type ApiResponseDiffKind = 'ADDED' | 'REMOVED' | 'CHANGED';

export type ApiResponseDiffFormat = 'JSON' | 'XML';

export interface ApiResponseDiffEntry {
  path: string;
  kind: ApiResponseDiffKind;
  before?: string | null;
  after?: string | null;
}

/** GET /api-requests/{id}/diff (#887): structural diff of two stored, masked response snapshots. */
export interface ApiResponseDiff {
  current_id: string;
  previous_id: string;
  format: ApiResponseDiffFormat;
  status_code_current?: number | null;
  status_code_previous?: number | null;
  duration_ms_delta?: number | null;
  bytes_delta?: number | null;
  added_count: number;
  removed_count: number;
  changed_count: number;
  truncated: boolean;
  either_response_truncated: boolean;
  entries: ApiResponseDiffEntry[];
}

export interface ApiRequestPage {
  content: ApiRequest[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

export interface SubmitApiRequestInput {
  connector_id: string;
  operation_id?: string | null;
  verb: string;
  request_path: string;
  request_headers?: Record<string, string>;
  query_params?: Record<string, string>;
  body_type?: ApiBodyType;
  request_content_type?: string | null;
  request_body?: string | null;
  form_fields?: ApiFormField[];
  binary_filename?: string | null;
  /** AF-613: per-request values for connector variables marked overridable. */
  variable_overrides?: Record<string, string>;
  justification?: string | null;
  scheduled_for?: string | null;
  submission_reason?: SubmissionReason;
  /** #979: a 6-field UTC cron expression or an ISO-8601 duration; excludes scheduled_for. */
  recurrence_rule?: string | null;
  recurrence_until?: string | null;
  /** The caller's own declined request that this one replaces (#1456). */
  resubmission_of?: string;
}

/**
 * GET /api-requests/{id}/composition (#1456): what the submitter sent, exactly as typed, so it may
 * hold a credential. Submitter only. A field that was not sent is absent, or empty for the maps and
 * `form_fields`.
 */
export interface StoredApiRequestComposition {
  connector_id: string;
  operation_id?: string | null;
  verb: string;
  request_path: string;
  request_headers: Record<string, string>;
  query_params: Record<string, string>;
  body_type: ApiBodyType;
  request_content_type?: string | null;
  request_body?: string | null;
  form_fields: ApiFormField[];
  binary_filename?: string | null;
  variable_overrides: Record<string, string>;
  justification?: string | null;
}

export interface ApiAiPreview {
  risk_score: number;
  risk_level: RiskLevel;
  summary: string;
  issues: string[];
}

export interface GeneratedApiCall {
  draft: string;
}

export interface PendingApiReview {
  api_request_id: string;
  connector_id: string;
  connector_name: string | null;
  submitted_by_user_id: string;
  /** The human an API-key submitter acted for (#874); null for a human submission. */
  on_behalf_of_user_id?: string | null;
  verb: string;
  request_path: string;
  write: boolean;
  justification: string | null;
  ai_analysis_id: string | null;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  ai_summary: string | null;
  current_stage: number;
  /** AF-613: how many connector variables the submitter overrode. */
  variable_override_count: number;
  /** Present when approving this request approves a recurring series (#979). */
  recurrence_rule?: string | null;
  recurrence_until?: string | null;
  created_at: string;
}

export interface PendingApiReviewPage {
  content: PendingApiReview[];
  page: number;
  size: number;
  total_elements: number;
  total_pages: number;
}

export interface ApiDecisionResponse {
  decision_id: string;
  decision: 'APPROVED' | 'REJECTED' | 'REQUESTED_CHANGES';
  resulting_status: QueryStatus;
  was_idempotent_replay: boolean;
}

// ── Data Lifecycle Manager (AF-499) ──────────────────────────────────────────

export type LifecycleAction = 'HARD_DELETE' | 'SOFT_DELETE' | 'PSEUDONYMIZE';
export type LifecycleTransform = 'SHA256_SALTED' | 'FORMAT_PRESERVING' | 'TOKENIZATION';
export type LifecycleSubjectType = 'USER_ID' | 'EMAIL' | 'CUSTOM';

// AF-519: shared erasure configuration — structured conditions + raw WHERE escape hatch.
export type ErasureConditionOperator =
  | 'EQUALS'
  | 'NOT_EQUALS'
  | 'LESS_THAN'
  | 'LESS_THAN_OR_EQUAL'
  | 'GREATER_THAN'
  | 'GREATER_THAN_OR_EQUAL'
  | 'IN'
  | 'NOT_IN'
  | 'IS_NULL';

export interface ErasureCondition {
  column: string;
  operator: ErasureConditionOperator;
  values: string[];
  negate: boolean;
}

export interface ErasureConditionSet {
  conditions: ErasureCondition[];
}
export type ErasureStatus =
  | 'PENDING_SCOPE_AI'
  | 'PENDING_REVIEW'
  | 'APPROVED'
  | 'EXECUTED'
  | 'REJECTED'
  | 'FAILED'
  | 'CANCELLED';

export interface RetentionPolicy {
  id: string;
  organization_id: string;
  datasource_id: string;
  datasource_name: string | null;
  name: string;
  description: string | null;
  target_table: string | null;
  target_columns: string[];
  classification_tag: string | null;
  timestamp_column: string;
  retention_window: string;
  action: LifecycleAction;
  transform_type: LifecycleTransform | null;
  soft_delete_column: string | null;
  conditions: ErasureConditionSet | null;
  raw_where: string | null;
  cron_schedule: string | null;
  last_run_at: string | null;
  next_run_at: string | null;
  enabled: boolean;
  created_by: string;
  created_at: string;
  updated_at: string;
}

export type RetentionPolicyPage = PageEnvelope<RetentionPolicy>;

export interface CreateRetentionPolicyRequest {
  datasource_id: string;
  name: string;
  description?: string | null;
  target_table?: string | null;
  target_columns?: string[];
  classification_tag?: string | null;
  timestamp_column: string;
  retention_window: string;
  action: LifecycleAction;
  transform_type?: LifecycleTransform | null;
  soft_delete_column?: string | null;
  conditions?: ErasureConditionSet | null;
  raw_where?: string | null;
  cron_schedule?: string | null;
  enabled?: boolean;
}

export type UpdateRetentionPolicyRequest = Omit<CreateRetentionPolicyRequest, 'datasource_id'>;

export interface LifecyclePreviewTableImpact {
  table: string | null;
  columns: string[];
  estimated_rows: number;
  method: string;
}

export interface LifecyclePreviewResponse {
  action: LifecycleAction;
  transform_type: LifecycleTransform | null;
  total_estimated_rows: number;
  tables: LifecyclePreviewTableImpact[];
}

export interface ErasureRequest {
  id: string;
  organization_id: string;
  datasource_id: string;
  datasource_name: string | null;
  subject_type: LifecycleSubjectType | null;
  subject_identifier: string | null;
  target_table: string | null;
  target_columns: string[];
  conditions: ErasureConditionSet | null;
  raw_where: string | null;
  status: ErasureStatus;
  reason: string | null;
  requested_by: string;
  requested_by_email: string | null;
  ai_scope_analysis_id: string | null;
  scope_snapshot: string | null;
  estimated_rows: number | null;
  affected_rows: number | null;
  executed_at: string | null;
  failure_reason: string | null;
  created_at: string;
  updated_at: string;
}

export type ErasureRequestPage = PageEnvelope<ErasureRequest>;

export interface SubmitErasureRequest {
  datasource_id: string;
  subject_type?: LifecycleSubjectType | null;
  subject_identifier?: string | null;
  target_table?: string | null;
  target_columns?: string[];
  conditions?: ErasureConditionSet | null;
  raw_where?: string | null;
  reason?: string | null;
}

// ── Request Groups: chaining & grouping (AF-501) ──────────────────────────────

export type RequestGroupStatus =
  | 'DRAFT'
  | 'PENDING_AI'
  | 'PENDING_REVIEW'
  | 'APPROVED'
  | 'EXECUTING'
  | 'EXECUTED'
  | 'REJECTED'
  | 'TIMED_OUT'
  | 'PARTIALLY_EXECUTED'
  | 'FAILED'
  | 'CANCELLED';

export type RequestGroupItemStatus =
  | 'PENDING'
  | 'EXECUTED'
  | 'FAILED'
  | 'SKIPPED'
  | 'CANCELLED';

export type RequestGroupTargetKind = 'QUERY' | 'API_CALL';

export interface RequestGroupItem {
  id: string;
  sequence_order: number;
  target_kind: RequestGroupTargetKind;
  datasource_id: string | null;
  datasource_name: string | null;
  sql_text: string | null;
  query_type: QueryType | null;
  transactional: boolean | null;
  api_connector_id: string | null;
  api_connector_name: string | null;
  operation_id: string | null;
  verb: string | null;
  request_path: string | null;
  /** API_CALL composition — present on the group detail response only, for DRAFT editing (#559). */
  request_headers: Record<string, string> | null;
  query_params: Record<string, string> | null;
  body_type: ApiBodyType | null;
  request_content_type: string | null;
  request_body: string | null;
  form_fields: ApiFormField[] | null;
  binary_filename: string | null;
  ai_analysis_id: string | null;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  /** Full embedded analysis — present on the group detail response only (AF-531). */
  ai_analysis: AiAnalysisDetail | null;
  /** SQL review findings recorded for a QUERY member at group submission (#864). */
  sql_review_findings?: SqlReviewFinding[];
  status: RequestGroupItemStatus;
  response_status_code: number | null;
  /** API_CALL: the stored response is incomplete. */
  response_truncated?: boolean;
  /** API_CALL: merged upstream pages and why the fetch stopped; absent for a single call. */
  pages_fetched?: number | null;
  pagination_stop_reason?: ApiPaginationStopReason | null;
  rows_affected: number | null;
  error_message: string | null;
  duration_ms: number | null;
  executed_at: string | null;
}

export interface RequestGroup {
  id: string;
  organization_id: string;
  submitted_by_user_id: string;
  submitted_by_display_name: string | null;
  /** The human an API-key submitter acted for (#874); null for a human submission. */
  on_behalf_of_user_id?: string | null;
  name: string;
  description: string | null;
  status: RequestGroupStatus;
  continue_on_error: boolean;
  scheduled_for: string | null;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  required_approvals: number | null;
  current_review_stage: number | null;
  error_message: string | null;
  execution_started_at: string | null;
  execution_completed_at: string | null;
  created_at: string;
  updated_at: string;
  items: RequestGroupItem[];
  /** Every recorded review decision (#1362); empty on list rows. */
  decisions?: GroupReviewDecision[];
  /** Approval progress while PENDING_REVIEW (#1362); absent in every other status. */
  review_progress?: ReviewProgress | null;
}

/** One recorded decision on a grouped request (#1362). */
export interface GroupReviewDecision {
  id: string;
  reviewer_id: string;
  /** Absent when the reviewer no longer resolves to a user. */
  reviewer?: ReviewerRef | null;
  /** The delegator a delegate decided for (#622); absent for a decision in the reviewer's own right. */
  on_behalf_of?: ReviewerRef | null;
  decision: 'APPROVED' | 'REJECTED';
  comment?: string | null;
  stage: number;
  decided_at: string;
}

export type RequestGroupPage = PaginatedResponse<RequestGroup>;

export interface RequestGroupItemBody {
  target_kind: RequestGroupTargetKind;
  datasource_id?: string | null;
  sql_text?: string | null;
  transactional?: boolean | null;
  api_connector_id?: string | null;
  operation_id?: string | null;
  verb?: string | null;
  request_path?: string | null;
  request_headers?: Record<string, string>;
  query_params?: Record<string, string>;
  body_type?: ApiBodyType;
  request_content_type?: string | null;
  request_body?: string | null;
  form_fields?: ApiFormField[];
  binary_filename?: string | null;
}

export interface SaveRequestGroupInput {
  name: string;
  description?: string | null;
  continue_on_error: boolean;
  items: RequestGroupItemBody[];
}

export interface SubmitRequestGroupInput {
  break_glass: boolean;
  scheduled_for?: string | null;
}

export interface PendingGroupReview {
  request_group_id: string;
  name: string;
  submitted_by_user_id: string;
  submitted_by_display_name: string | null;
  member_count: number;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  current_stage: number;
  required_approvals: number;
  created_at: string;
}

export type PendingGroupReviewPage = PaginatedResponse<PendingGroupReview>;

export interface GroupDecision {
  decision_id: string;
  decision: 'APPROVED' | 'REJECTED';
  resulting_status: RequestGroupStatus;
  idempotent_replay: boolean;
}

// --- AF-522: custom roles & fine-grained permissions ---

/** One role row from GET /api/v1/admin/roles (snake_case wire format). */
export interface RoleSummary {
  id: string;
  organization_id: string;
  name: string;
  description: string | null;
  /** Built-in system role (immutable) vs. an org-defined custom role. */
  system: boolean;
  permissions: string[];
  assigned_user_count: number;
  created_at: string;
  updated_at: string;
}

/** One row of GET /api/v1/admin/roles/options: what a role select needs, without the permissions. */
export type RoleOptionSummary = Pick<RoleSummary, 'id' | 'name' | 'system'>;

/** GET /api/v1/admin/roles/{id} returns the same shape as the list rows. */
export type RoleDetail = RoleSummary;

export interface CreateRoleInput {
  name: string;
  description?: string | null;
  permissions: string[];
}

export interface UpdateRoleInput {
  name?: string;
  description?: string | null;
  permissions?: string[];
}

export interface PermissionCatalogGroup {
  group: string;
  permissions: string[];
}

/** GET /api/v1/admin/permissions — the fixed, code-defined permission catalog. */
export interface PermissionCatalog {
  groups: PermissionCatalogGroup[];
}

// --- AF-623: sensitive-data discovery ---

export type DiscoveryDetector = 'EMAIL' | 'CREDIT_CARD' | 'SSN' | 'IBAN' | 'PHONE' | 'AI';
export type DiscoveryFindingStatus = 'PENDING' | 'CONFIRMED' | 'DISMISSED' | 'STALE';
export type DiscoveryDecision = 'CONFIRM' | 'DISMISS';
export type DiscoveryRowStatus =
  | 'SUCCESS'
  | 'NOT_FOUND'
  | 'INVALID_STATE'
  | 'TAG_CONFLICT'
  | 'ERROR';

export interface DiscoveryScanConfig {
  datasource_id: string;
  enabled: boolean;
  sample_size: number;
  scan_interval_hours: number;
  ai_classification_enabled: boolean;
  last_scan_at: string | null;
  last_scan_error: string | null;
}

/** Partial update — omitted fields keep their current value. */
export interface UpdateDiscoveryConfigInput {
  enabled?: boolean;
  sample_size?: number;
  scan_interval_hours?: number;
  ai_classification_enabled?: boolean;
}

export interface DiscoveryFinding {
  id: string;
  schema_name: string | null;
  table_name: string;
  column_name: string;
  classification: DataClassification;
  detector: DiscoveryDetector;
  confidence: number;
  sample_redacted: string | null;
  rationale: string | null;
  match_count: number;
  sample_count: number;
  status: DiscoveryFindingStatus;
  first_detected_at: string;
  last_detected_at: string;
  decided_by: string | null;
  decided_at: string | null;
}

export type DiscoveryFindingPage = PageEnvelope<DiscoveryFinding>;

export interface BulkDiscoveryDecisionInput {
  finding_ids: string[];
  decision: DiscoveryDecision;
}

export interface BulkDiscoveryDecisionRow {
  finding_id: string;
  status: DiscoveryRowStatus;
  new_status: DiscoveryFindingStatus | null;
}

export interface BulkDiscoveryDecisionResult {
  results: BulkDiscoveryDecisionRow[];
}

// --- Least-privilege intelligence: unused-grant analytics (#625) ---

export type GrantResourceKind = 'DATASOURCE' | 'API_CONNECTOR';

export type GrantUsageRecommendation =
  | 'INSUFFICIENT_DATA'
  | 'NEVER_USED'
  | 'STALE'
  | 'OVER_SCOPED'
  | 'ACTIVE';

/**
 * One standing grant in the over-provisioned access report.
 *
 * The nullable numbers are facts, not missing data, and must not be coerced to 0 for display:
 * - `granted_target_count` / `unused_target_count` null → the grant is *unrestricted* (it allows
 *   every table or operation), so there is no scope to under-use and it is never `OVER_SCOPED`.
 * - `days_since_last_use` null → the grant has **never** been used. Rendering that as 0 would read
 *   as "used today", the opposite conclusion.
 * - `usage_per_week` null → the observation window is under a day, so any rate would be noise.
 */
export interface OverProvisionedGrant {
  id: string;
  resource_kind: GrantResourceKind;
  resource_id: string;
  resource_name: string;
  permission_id: string;
  user_id: string;
  user_email: string;
  user_display_name: string | null;
  granted_at: string;
  expires_at: string | null;
  granted_target_count: number | null;
  used_targets: string[];
  used_target_count: number;
  unused_target_count: number | null;
  usage_count: number;
  first_used_at: string | null;
  last_used_at: string | null;
  observed_since: string;
  days_since_last_use: number | null;
  usage_per_week: number | null;
  recommendation: GrantUsageRecommendation;
}

export type OverProvisionedGrantPage = PageEnvelope<OverProvisionedGrant>;

// --- Privileged-access report: QUERY_ADMIN holders and break-glass grantees (#968) ---

/** A path by which a user can reach data without appearing in any permission table. */
export type StandingBypassKind = 'QUERY_ADMIN' | 'BREAK_GLASS';

/** Where a permission contribution comes from: the user's own row, or a group row via membership. */
export type DatasourcePermissionSourceKind = 'DIRECT' | 'GROUP';

/** The role that carries a user's QUERY_ADMIN bypass — the system ADMIN role or a custom role. */
export interface PrivilegedAccessQueryAdmin {
  role_id: string | null;
  role_name: string | null;
  system_role: boolean;
}

/** One unexpired can_break_glass contribution on an active datasource. `expires_at` null = never. */
export interface PrivilegedAccessBreakGlassGrant {
  datasource_id: string;
  datasource_name: string;
  source_kind: DatasourcePermissionSourceKind;
  source_id: string;
  group_id: string | null;
  group_name: string | null;
  expires_at: string | null;
}

/**
 * Every query the user submitted in the organization, plus the break-glass subset. The null
 * timestamps mean "never" — rendering them as a date would invent an event.
 */
export interface PrivilegedAccessEvidence {
  submitted_query_count: number;
  last_submitted_at: string | null;
  break_glass_execution_count: number;
  last_break_glass_at: string | null;
}

/**
 * One identity in the privileged-access report — never one row per grant. `bypass_kinds` is never
 * empty; `query_admin` is non-null iff it contains QUERY_ADMIN, and `break_glass_grants` is
 * non-empty iff it contains BREAK_GLASS.
 */
export interface PrivilegedAccessRow {
  user_id: string;
  email: string;
  display_name: string | null;
  role_id: string | null;
  role_name: string | null;
  system_role: boolean;
  bypass_kinds: StandingBypassKind[];
  query_admin: PrivilegedAccessQueryAdmin | null;
  break_glass_grants: PrivilegedAccessBreakGlassGrant[];
  evidence: PrivilegedAccessEvidence;
}

export type PrivilegedAccessPage = PageEnvelope<PrivilegedAccessRow>;

// --- Decision traces (#859, #967) and the effective-access reverse index (#859) ---

/** How one stage of a decision trace resolved. A SKIP is a stage that did not apply — never hidden. */
export type DecisionStepOutcome = 'ALLOW' | 'DENY' | 'MATCH' | 'NO_MATCH' | 'SKIP';

// The three step enums are deliberately separate — the backend keeps one per decision kind (#967).
export type QueryDecisionStepKind =
  | 'DATASOURCE_GATES'
  | 'QUOTA'
  | 'SQL_PARSE'
  | 'EFFECTIVE_PERMISSION'
  | 'CHANGE_LEDGER'
  | 'SQL_REVIEW'
  | 'BYTES_SCANNED_CAP'
  | 'DATA_BUDGET'
  | 'ROUTING_POLICIES'
  | 'DECISION_HOOK'
  | 'GRANT_FAST_PATH'
  | 'REVIEW_PLAN'
  | 'ELIGIBLE_REVIEWERS'
  | 'ROW_SECURITY'
  | 'MASKING'
  | 'BREAK_GLASS';

export type ApiDecisionStepKind =
  | 'CONNECTOR_GATES'
  | 'CALL_CLASSIFICATION'
  | 'SCHEMA_VALIDATION'
  | 'OPERATION_PERMISSION'
  | 'ROUTING_POLICIES'
  | 'REVIEW_REQUIREMENT'
  | 'ELIGIBLE_REVIEWERS'
  | 'RESPONSE_MASKING'
  | 'BREAK_GLASS';

export type DeploymentDecisionStepKind =
  | 'PIPELINE_GATES'
  | 'TRIGGER_PERMISSION'
  | 'FREEZE_WINDOW'
  | 'ROUTING_POLICIES'
  | 'ENVIRONMENT_POLICY'
  | 'ELIGIBLE_REVIEWERS'
  | 'SCHEDULED_RELEASE'
  | 'LINKED_QUERIES'
  | 'GATE_RELEASABILITY'
  | 'BREAK_GLASS';

/** The AI outcome a trace assumes; the server treats an omitted value as SKIPPED. */
export type SimulatedAiOutcome = 'COMPLETED' | 'SKIPPED' | 'FAILED';

/** One stage of a decision trace. `details` omits null values (the backend serializes non_null). */
export interface DecisionTraceStep<K extends string> {
  step: K;
  outcome: DecisionStepOutcome;
  reason: string;
  details: Record<string, unknown>;
}

/** One enabled routing policy as evaluated by the ROUTING_POLICIES step, in priority order. */
export interface RoutingPolicyTraceEntry {
  policy_id: string;
  name: string;
  priority: number;
  action: RoutingAction;
  required_approvals?: number;
  matched: boolean;
  decisive: boolean;
}

/** `resulting_status` is omitted when a stage refused the request outright. */
export interface DecisionTraceEnvelope<K extends string> {
  steps: DecisionTraceStep<K>[];
  resulting_status?: QueryStatus;
  caveats: SimulationCaveat[];
}

export interface AccessSimulationRequest {
  user_id: string;
  datasource_id: string;
  sql: string;
  ai_outcome?: SimulatedAiOutcome;
  risk_level?: RiskLevel;
  risk_score?: number;
}

export interface AccessSimulationResult extends DecisionTraceEnvelope<QueryDecisionStepKind> {
  /** The routing context the policies were evaluated against; omitted when routing never ran. */
  evaluated_context?: Record<string, unknown>;
  /** The AI outcome the trace ran under — supplied, or derived from the datasource (#1518). */
  ai_outcome?: SimulatedAiOutcome;
}

/**
 * Conditions of an API routing policy (#1330): a flat AND of the keys that are present. The backend
 * omits nulls, so an unconstrained scalar is absent rather than null.
 */
export interface ApiRoutingConditions {
  write?: boolean | null;
  verbs: string[];
  operations: string[];
  min_risk_level?: RiskLevel | null;
  budget_exhausted?: boolean | null;
  min_budget_used_percent?: number | null;
}

export interface ApiRoutingPolicy {
  id: string;
  /** Absent for an organization-wide policy. */
  connector_id?: string | null;
  name: string;
  conditions: ApiRoutingConditions;
  /** Stored condition keys routing does not read — only on a row written outside the admin API. */
  unknown_condition_keys: string[];
  action: RoutingAction;
  required_approvals?: number | null;
  priority: number;
  enabled: boolean;
  created_at: string;
  updated_at: string;
  version: number;
}

export interface ApiRoutingConditionsInput {
  write?: boolean | null;
  verbs?: string[];
  operations?: string[];
  min_risk_level?: RiskLevel | null;
  budget_exhausted?: boolean | null;
  min_budget_used_percent?: number | null;
}

export interface ApiRoutingPolicyInput {
  connector_id: string | null;
  name: string;
  conditions: ApiRoutingConditionsInput;
  action: RoutingAction;
  required_approvals: number | null;
  priority: number;
  enabled: boolean;
}

/** PUT is a full replace and carries the version last read (stale → 409). */
export interface UpdateApiRoutingPolicyInput extends ApiRoutingPolicyInput {
  version: number;
}

export interface ApiCallSimulationRequest {
  user_id: string;
  connector_id: string;
  operation_id?: string;
  verb?: string;
  ai_outcome?: SimulatedAiOutcome;
  risk_level?: RiskLevel;
}

export type ApiCallSimulationResult = DecisionTraceEnvelope<ApiDecisionStepKind>;

export interface DeploymentSimulationRequest {
  user_id: string;
  pipeline_id: string;
  environment_id: string;
  version: string;
  ai_outcome?: SimulatedAiOutcome;
  risk_level?: RiskLevel;
  scheduled_for?: string;
  at?: string;
}

export interface DeploymentSimulationResult
  extends DecisionTraceEnvelope<DeploymentDecisionStepKind> {
  /** The verdict of the same function the CI gate blocks on. Always present. */
  releasable: boolean;
  evaluated_at?: string;
}

export type StatementCapability = 'READ' | 'WRITE' | 'DDL';

// ── Effective-permission explorer (#946) ─────────────────────────────────────

export type RowCapSource = 'OVERRIDE' | 'DATASOURCE_CAP' | 'GLOBAL_CEILING' | 'ROW_LIMIT_POLICY';

export type EffectiveCapabilityKind = 'READ' | 'WRITE' | 'DDL' | 'BREAK_GLASS';

export type AccessTargetMatchKind = 'EVERYONE' | 'ROLE' | 'GROUP' | 'USER';

export type PermissionSourceKind = 'DIRECT' | 'GROUP';

export interface EffectivePermissionGrant {
  grant_id: string;
  source_kind: PermissionSourceKind;
  group_id?: string | null;
  group_name?: string | null;
  expires_at?: string | null;
  row_limit_override?: number | null;
  bytes_scanned_limit_override?: number | null;
  access_grant_request_id?: string | null;
}

export interface EffectiveAttributedValue {
  value: string;
  grant_ids: string[];
}

export interface EffectivePermissionScope {
  unrestricted: boolean;
  entries: EffectiveAttributedValue[];
}

export interface EffectiveRowCap {
  value: number;
  source: RowCapSource;
  override?: number | null;
  datasource_cap: number;
  global_ceiling: number;
  grant_ids: string[];
}

export interface AccessTargetMatch {
  kind: AccessTargetMatchKind;
  ref?: string | null;
  name?: string | null;
}

export interface EffectivePermission {
  user: { id: string; email: string; display_name?: string | null };
  datasource: { id: string; name: string; db_type: DbType };
  has_grant: boolean;
  query_admin: boolean;
  expires_at?: string | null;
  grants: EffectivePermissionGrant[];
  capabilities: { capability: EffectiveCapabilityKind; granted: boolean; grant_ids: string[] }[];
  allowed_schemas: EffectivePermissionScope;
  allowed_tables: EffectivePermissionScope;
  restricted_columns: EffectiveAttributedValue[];
  denied_columns: EffectiveAttributedValue[];
  denied_schemas: EffectiveAttributedValue[];
  denied_tables: EffectiveAttributedValue[];
  denied_shapes: EffectiveAttributedValue[];
  row_cap: EffectiveRowCap;
  bytes_scanned_limit?: { value: number; grant_ids: string[] } | null;
  table_row_limits: {
    policy_id: string;
    schema_name?: string | null;
    table_name: string;
    max_rows: number;
    matched_by: AccessTargetMatch[];
  }[];
  masked_columns: {
    policy_id: string;
    column_ref: string;
    strategy: MaskingStrategy;
    params?: Record<string, string>;
  }[];
  revealed_masks: {
    policy_id: string;
    column_ref: string;
    strategy: MaskingStrategy;
    revealed_by: AccessTargetMatch[];
  }[];
  retention_masks?: { policy_id: string; column_ref: string; strategy: MaskingStrategy }[];
  soft_delete_filters?: { policy_id: string; table_ref: string; column_name: string }[];
  row_security: {
    policy_id: string;
    table_ref: string;
    column_name: string;
    operator: RowSecurityOperator;
    values: unknown[];
    value_type: RowSecurityValueType;
    value_expression: string;
    matched_by: AccessTargetMatch[];
  }[];
}

export type AccessSourceKind =
  | 'DIRECT_PERMISSION'
  | 'GROUP_PERMISSION'
  | 'JIT_GRANT'
  | 'QUERY_ADMIN_BYPASS'
  | 'BREAK_GLASS';

export type EffectiveAccessTableScope = 'ALL_TABLES' | 'ALLOW_LISTED';

export interface EffectiveAccessSource {
  kind: AccessSourceKind;
  source_id?: string;
  group_id?: string;
  group_name?: string;
  grants_capability: boolean;
  table_scope?: EffectiveAccessTableScope;
  covering_allow_list_entry?: string;
  expires_at?: string;
  pre_approve_queries: boolean;
}

/**
 * One identity in the reverse index. `granted` is "can do this", `can_break_glass` is "can do it
 * anyway" — the two are never folded together.
 */
export interface EffectiveAccessRow {
  user_id: string;
  email: string;
  display_name?: string;
  role_name?: string;
  granted: boolean;
  table_scope?: EffectiveAccessTableScope;
  effective_expires_at?: string;
  can_break_glass: boolean;
  sources: EffectiveAccessSource[];
}

export type EffectiveAccessPage = PageEnvelope<EffectiveAccessRow>;

// --- Reviewer delegation (#622) ---

/** Resource kinds a delegation can be narrowed to. Null scope = every review queue. */
export type DelegationScopeKind = 'DATASOURCE' | 'API_CONNECTOR';

/** Derived from the window and revoked_at — never stored. */
export type ReviewDelegationStatus = 'SCHEDULED' | 'ACTIVE' | 'EXPIRED' | 'REVOKED';

export interface ReviewDelegationParty {
  id: string;
  email: string | null;
  display_name: string | null;
}

export interface ReviewDelegation {
  id: string;
  delegator: ReviewDelegationParty;
  delegate: ReviewDelegationParty;
  scope_kind: DelegationScopeKind | null;
  scope_id: string | null;
  scope_name: string | null;
  reason: string | null;
  starts_at: string;
  ends_at: string;
  revoked_at: string | null;
  status: ReviewDelegationStatus;
  created_at: string;
}

export interface MyReviewDelegations {
  granted: ReviewDelegation[];
  received: ReviewDelegation[];
}

export interface DelegateCandidate {
  id: string;
  email: string | null;
  display_name: string | null;
}

export interface CreateReviewDelegationInput {
  delegateUserId: string;
  scopeKind?: DelegationScopeKind | null;
  scopeId?: string | null;
  reason?: string | null;
  startsAt: string;
  endsAt: string;
}

// ─── Deployment governance (#696, epic AF-682) ─────────────────────────────────

export type PipelineProvider =
  | 'GITHUB_ACTIONS'
  | 'GITLAB_CI'
  | 'AZURE_PIPELINES'
  | 'JENKINS'
  | 'CIRCLECI'
  | 'BITBUCKET_PIPELINES'
  | 'GENERIC';

export type FreezeBehavior = 'HOLD' | 'REJECT';

export type DeploymentOutcome = 'SUCCEEDED' | 'FAILED' | 'ROLLED_BACK';

// ─── Post-deployment verification (#1023–#1027) ───

/** `PENDING` until the first outcome report; `FAILED` flips the request to `FAILED` (#1025). */
export type VerificationStatus = 'PENDING' | 'RUNNING' | 'PASSED' | 'FAILED' | 'SKIPPED';

export type VerificationCheckKind = 'HTTP_HEALTH' | 'PROMQL_THRESHOLD';

/** Who took a sample (#1331): the scheduled job, or the pipeline pushing one of its own. */
export type VerificationSampleSource = 'JOB' | 'PIPELINE';

export type VerificationComparator = 'LT' | 'LTE' | 'GT' | 'GTE';

/** How a check's credential is sent (#1333): `Authorization: Bearer …` or a named header. */
export type VerificationCredentialType = 'BEARER' | 'HEADER';

/**
 * A check's credential on the wire (#1333). `secret` is write-only: omitted, the stored secret of
 * the same-named check is kept and only `type` / `header_name` change.
 */
export interface VerificationCredentialInput {
  type: VerificationCredentialType;
  header_name?: string | null;
  secret?: string | null;
}

/** What a response says about a check's credential — never the secret itself. */
export interface VerificationCredentialView {
  type: VerificationCredentialType;
  header_name?: string | null;
  secret_configured: boolean;
}

/** Credential fields shared by both check kinds (#1333). Omitted = keep what is stored. */
interface VerificationCheckCredentialInput {
  credential?: VerificationCredentialInput | null;
  /** Removes the stored credential; wins over `credential`. */
  clear_credential?: boolean | null;
}

/** Request shape of an HTTP health check — `expected_status` defaults to 200 server-side. */
export interface HttpHealthCheckInput extends VerificationCheckCredentialInput {
  kind: 'HTTP_HEALTH';
  name: string;
  url: string;
  expected_status?: number | null;
  body_contains?: string | null;
}

/** Request shape of a PromQL threshold check — `no_data_is_failure` defaults to true. */
export interface PromqlThresholdCheckInput extends VerificationCheckCredentialInput {
  kind: 'PROMQL_THRESHOLD';
  name: string;
  prometheus_url: string;
  query: string;
  comparator: VerificationComparator;
  threshold: number;
  no_data_is_failure?: boolean | null;
}

export type VerificationCheckInput = HttpHealthCheckInput | PromqlThresholdCheckInput;

export interface DeploymentVerificationConfigInput {
  /** ISO-8601 duration, PT1M..PT24H. */
  window: string;
  /** ISO-8601 duration, PT30S..window. */
  sample_interval: string;
  failure_threshold: number;
  /** 1..20; threshold for pipeline-pushed samples (#1331). Null/omitted = `failure_threshold`. */
  pipeline_failure_threshold?: number | null;
  checks: VerificationCheckInput[];
}

/** Response check — flat like the server record; the other kind's fields are omitted. */
export interface VerificationCheck {
  kind: VerificationCheckKind;
  name: string;
  url?: string | null;
  expected_status?: number | null;
  body_contains?: string | null;
  prometheus_url?: string | null;
  query?: string | null;
  comparator?: VerificationComparator | null;
  threshold?: number | null;
  no_data_is_failure?: boolean | null;
  /** #1333 — omitted when the check has none. */
  credential?: VerificationCredentialView | null;
}

export interface DeploymentVerificationConfig {
  window: string;
  sample_interval: string;
  failure_threshold: number;
  pipeline_failure_threshold?: number | null;
  checks: VerificationCheck[];
}

/** The config a request was verified against (#1027) — no check targets, by design. */
export interface DeploymentVerificationSnapshot {
  window?: string | null;
  sample_interval?: string | null;
  failure_threshold: number;
  check_count: number;
  /** The effective threshold for pipeline-pushed samples (#1331). */
  pipeline_failure_threshold?: number | null;
}

export interface DeploymentVerificationSample {
  id: string;
  deployment_request_id: string;
  check_name: string;
  /** Omitted on a pipeline-pushed sample (#1331). */
  check_kind?: VerificationCheckKind | null;
  sampled_at: string;
  passed: boolean;
  observed_value?: string | null;
  detail?: string | null;
  source?: VerificationSampleSource | null;
  /** The pipeline's idempotency key; set on a pushed sample only. */
  step_key?: string | null;
}

/** Same literals as RoutingAction; a distinct alias keeps the deploygov surface self-describing. */
export type DeploymentRoutingAction = RoutingAction;

export type DeploymentRollbackReviewStatus = 'PENDING_REVIEW' | 'REVIEWED';

export interface DeploymentPipeline {
  id: string;
  name: string;
  provider: PipelineProvider;
  repository_url: string | null;
  project_ref: string | null;
  review_plan_id: string | null;
  ai_analysis_enabled: boolean;
  ai_config_id: string | null;
  active: boolean;
  created_at: string;
  updated_at: string | null;
}

export type DeploymentPipelinePage = PageEnvelope<DeploymentPipeline>;

export interface CreateDeploymentPipelineInput {
  name: string;
  provider: PipelineProvider;
  repository_url?: string | null;
  project_ref?: string | null;
  review_plan_id?: string | null;
  ai_analysis_enabled?: boolean;
  ai_config_id?: string | null;
}

export interface UpdateDeploymentPipelineInput {
  name?: string | null;
  provider?: PipelineProvider | null;
  repository_url?: string | null;
  project_ref?: string | null;
  review_plan_id?: string | null;
  clear_review_plan?: boolean;
  ai_analysis_enabled?: boolean | null;
  ai_config_id?: string | null;
  clear_ai_config?: boolean;
  active?: boolean | null;
}

export interface DeploymentEnvironment {
  id: string;
  pipeline_id: string;
  name: string;
  /** Free-form grouping labels (#741). Never null — the server defaults to `[]`. */
  tags: string[];
  /** Position in the pipeline's promotion ladder — unique per pipeline (#877). */
  sort_order: number;
  require_review: boolean;
  required_approvals: number | null;
  review_plan_id: string | null;
  allow_break_glass: boolean;
  /** Releases wait for an approved ServiceNow / Jira change ticket (#990, #993). */
  change_ticket_required: boolean;
  /** The datasource this environment's schema changes land on; null = deploy-only (#877). */
  datasource_id: string | null;
  /** Omitted when verification is off (#1023). */
  verification?: DeploymentVerificationConfig | null;
  created_at: string;
}

export interface CreateDeploymentEnvironmentInput {
  name: string;
  tags?: string[];
  /** Omitted or null appends after the pipeline's current last environment (#877). */
  sort_order?: number | null;
  require_review?: boolean;
  required_approvals?: number | null;
  review_plan_id?: string | null;
  allow_break_glass?: boolean;
  change_ticket_required?: boolean;
  datasource_id?: string | null;
  verification?: DeploymentVerificationConfigInput | null;
}

export interface UpdateDeploymentEnvironmentInput {
  name?: string | null;
  /**
   * Omitted or null leaves the stored tags unchanged — send `[]` to clear them.
   * There is deliberately no `clear_tags` flag on the server.
   */
  tags?: string[] | null;
  sort_order?: number | null;
  require_review?: boolean | null;
  required_approvals?: number | null;
  clear_required_approvals?: boolean;
  review_plan_id?: string | null;
  clear_review_plan?: boolean;
  allow_break_glass?: boolean | null;
  change_ticket_required?: boolean | null;
  /** Null leaves the binding unchanged; `clear_datasource: true` unbinds and wins (#877). */
  datasource_id?: string | null;
  clear_datasource?: boolean;
  /** Null leaves the config unchanged; `clear_verification: true` removes it and wins (#1023). */
  verification?: DeploymentVerificationConfigInput | null;
  clear_verification?: boolean;
}

export interface DeploymentPipelinePermission {
  id: string;
  pipeline_id: string;
  user_id: string;
  user_email: string | null;
  user_display_name: string | null;
  can_trigger: boolean;
  can_break_glass: boolean;
  expires_at: string | null;
  created_at: string;
}

export interface DeploymentPipelineGroupPermission {
  id: string;
  pipeline_id: string;
  group_id: string;
  group_name: string | null;
  member_count: number;
  can_trigger: boolean;
  can_break_glass: boolean;
  expires_at: string | null;
  created_at: string;
}

export interface GrantDeploymentPermissionInput {
  user_id: string;
  can_trigger?: boolean;
  can_break_glass?: boolean;
  expires_at?: string | null;
}

export interface GrantDeploymentGroupPermissionInput {
  group_id: string;
  can_trigger?: boolean;
  can_break_glass?: boolean;
  expires_at?: string | null;
}

export interface UpdateDeploymentPermissionInput {
  can_trigger?: boolean;
  can_break_glass?: boolean;
  expires_at?: string | null;
}

export interface DeploymentFreezeWindow {
  id: string;
  pipeline_id: string | null;
  environment_id: string | null;
  starts_at: string | null;
  ends_at: string | null;
  /**
   * ISO weekday numbers, Monday = 1 … Sunday = 7. Absent on a one-off window —
   * the backend omits the field rather than sending an empty array.
   */
  days_of_week: number[] | null;
  start_time: string | null;
  end_time: string | null;
  timezone: string | null;
  behavior: FreezeBehavior;
  reason: string | null;
  enabled: boolean;
  created_at: string;
}

export type DeploymentFreezeWindowPage = PageEnvelope<DeploymentFreezeWindow>;

/** POST and PUT take the same full-replacement record. */
export interface DeploymentFreezeWindowInput {
  pipeline_id?: string | null;
  environment_id?: string | null;
  starts_at?: string | null;
  ends_at?: string | null;
  days_of_week?: number[] | null;
  start_time?: string | null;
  end_time?: string | null;
  timezone?: string | null;
  behavior: FreezeBehavior;
  reason?: string | null;
  enabled?: boolean;
}

export interface DeploymentRoutingConditions {
  environments: string[];
  providers: PipelineProvider[];
  min_risk_level: RiskLevel | null;
  version_globs: string[];
  days_of_week: number[];
  start_time: string | null;
  end_time: string | null;
  timezone: string | null;
}

export interface DeploymentRoutingConditionsInput {
  environments?: string[] | null;
  providers?: PipelineProvider[] | null;
  min_risk_level?: RiskLevel | null;
  version_globs?: string[] | null;
  days_of_week?: number[] | null;
  start_time?: string | null;
  end_time?: string | null;
  timezone?: string | null;
}

export interface DeploymentRoutingPolicy {
  id: string;
  pipeline_id: string | null;
  name: string;
  conditions: DeploymentRoutingConditions;
  action: DeploymentRoutingAction;
  required_approvals: number | null;
  priority: number;
  enabled: boolean;
  created_at: string;
}

export interface CreateDeploymentRoutingPolicyInput {
  pipeline_id?: string | null;
  name: string;
  conditions?: DeploymentRoutingConditionsInput | null;
  action: DeploymentRoutingAction;
  required_approvals?: number | null;
  priority?: number | null;
  enabled?: boolean | null;
}

export interface UpdateDeploymentRoutingPolicyInput {
  pipeline_id?: string | null;
  clear_pipeline?: boolean;
  name?: string | null;
  conditions?: DeploymentRoutingConditionsInput | null;
  action?: DeploymentRoutingAction | null;
  required_approvals?: number | null;
  priority?: number | null;
  enabled?: boolean | null;
}

export interface DeploymentDecision {
  id: string;
  reviewer_id: string;
  /** Omitted when the reviewer's user row no longer exists — fall back to `reviewer_id`. */
  reviewer_email?: string | null;
  reviewer_display_name?: string | null;
  /**
   * The reviewer (#1361) with the role held when deciding (#1368; the current role for an older
   * decision); omitted when the user row is gone.
   */
  reviewer?: ReviewerRef | null;
  decision: ReviewDecisionType;
  comment: string | null;
  stage: number;
  decided_at: string;
}

/** Which start instant the lead-time sample used (#984). */
export type LeadTimeSource = 'COMMIT_TIMESTAMP' | 'SUBMITTED_AT' | 'MIXED';

/**
 * Read-time DORA + approval-SLA metrics (#984). The backend omits null fields, so every
 * percentile, rate and `lead_time.source` is optional — a missing value means "no data".
 */
export interface DeploymentMetricsPeriod {
  from: string;
  to: string;
}

export interface DeploymentMetricsFrequency {
  total: number;
  per_day: number;
}

export interface DeploymentMetricsLeadTime {
  p50_seconds?: number | null;
  p95_seconds?: number | null;
  sample_size: number;
  source?: LeadTimeSource | null;
}

export interface DeploymentMetricsChangeFailureRate {
  rate?: number | null;
  failed: number;
  rolled_back: number;
  unreported: number;
  executed: number;
}

export interface DeploymentMetricsTimeToRestore {
  p50_seconds?: number | null;
  p95_seconds?: number | null;
  restored: number;
  open_incidents: number;
}

export interface DeploymentMetricsApprovalLatency {
  p50_seconds?: number | null;
  p95_seconds?: number | null;
  sample_size: number;
}

export interface DeploymentMetricsTimeoutRate {
  rate?: number | null;
  timed_out: number;
  entered_review: number;
}

/** One zero-filled UTC day of the window. */
export interface DeploymentMetricsDaily {
  date: string;
  deployments: number;
  failed: number;
  rolled_back: number;
}

/** The metric blocks shared by the aggregate read and each breakdown entry. */
export interface DeploymentMetricsBlocks {
  deployment_frequency: DeploymentMetricsFrequency;
  lead_time: DeploymentMetricsLeadTime;
  change_failure_rate: DeploymentMetricsChangeFailureRate;
  time_to_restore: DeploymentMetricsTimeToRestore;
  approval_latency: DeploymentMetricsApprovalLatency;
  timeout_rate: DeploymentMetricsTimeoutRate;
  break_glass_count: number;
}

export interface DeploymentMetrics extends DeploymentMetricsBlocks {
  period: DeploymentMetricsPeriod;
  daily: DeploymentMetricsDaily[];
}

/** One (pipeline, environment) entry of `GET /deployment-metrics/environments` (#987). */
export interface DeploymentEnvironmentMetrics extends DeploymentMetricsBlocks {
  pipeline_id: string;
  pipeline_name: string;
  environment_id: string;
  environment_name: string;
}

export interface DeploymentEnvironmentMetricsBreakdown {
  period: DeploymentMetricsPeriod;
  environments: DeploymentEnvironmentMetrics[];
}

/**
 * A governed query request a deployment ships (#1030); status and type are read live. A query that
 * no longer exists keeps its link with the live fields omitted on the wire.
 */
export interface DeploymentLinkedQuery {
  query_request_id: string;
  sequence_order: number;
  status?: QueryStatus | null;
  query_type?: QueryType | null;
  datasource_id?: string | null;
  /** Omitted on the wire when null, so it arrives as `undefined`. */
  datasource_name?: string | null;
}

export interface DeploymentRequest {
  id: string;
  pipeline_id: string;
  pipeline_name: string | null;
  provider: PipelineProvider | null;
  environment_id: string;
  environment_name: string | null;
  submitted_by: string;
  submitted_by_email: string | null;
  /** The human an API-key submitter acted for (#874); null for a human submission. */
  on_behalf_of_user_id?: string | null;
  on_behalf_of_email?: string | null;
  version: string;
  commit_sha: string | null;
  artifact_ref: string | null;
  run_url: string | null;
  external_run_id: string | null;
  metadata: Record<string, unknown>;
  status: QueryStatus;
  submission_reason: SubmissionReason;
  justification: string | null;
  ai_analysis_id: string | null;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  ai_summary: string | null;
  required_approvals: number;
  scheduled_for: string | null;
  outcome: DeploymentOutcome | null;
  outcome_reported_at: string | null;
  outcome_detail: string | null;
  created_at: string;
  /** Always [] on the list endpoint; populated on the detail endpoint. */
  decisions: DeploymentDecision[];
  /**
   * Approvals collected and the approver rules still awaited (#1361). Detail endpoint only, and
   * only while `PENDING_REVIEW` — omitted otherwise.
   */
  review_progress?: ReviewProgress | null;
  /** Detail endpoint only: when the submitter may next nudge (#1455); sent only to them, only in review. */
  nudge_available_at?: string | null;
  /**
   * Whether *this* viewer may record a decision right now — the same predicate the approve/reject
   * endpoints enforce (not the submitter, still `PENDING_REVIEW`, holds `DEPLOYMENT_REVIEW`, and
   * matches the resolved review plan's stage-1 approver rules unless `REVIEW_OVERRIDE`). Resolved
   * server-side because the plan's approver rules are not derivable from this payload. Detail
   * endpoint only — always false on the list endpoint.
   */
  can_review: boolean;
  /** Mirrors the environment's flag (#994). */
  change_ticket_required?: boolean;
  /** Absent when no ticket is linked (#994). */
  change_ticket?: DeploymentTicketRef | null;
  /** Never null on the wire (#1025). */
  verification_status: VerificationStatus;
  verification_started_at?: string | null;
  verification_finished_at?: string | null;
  verification_detail?: string | null;
  /** The config the window was opened with (#1027); absent when never verified. */
  verification_snapshot?: DeploymentVerificationSnapshot | null;
  /**
   * The governed queries this deployment ships (#1030), in trigger order. Never null; populated on
   * the detail endpoint, always [] on the list endpoint.
   */
  linked_queries: DeploymentLinkedQuery[];
}

export type DeploymentRequestPage = PageEnvelope<DeploymentRequest>;

export type DeploymentTicketDecision = 'APPROVED' | 'REJECTED';

/**
 * The linked change ticket that explains a deployment's state (#993, #994): the newest rejected
 * one, else the newest approved one, else the newest linked one.
 */
export interface DeploymentTicketRef {
  system: 'SERVICENOW' | 'JIRA';
  external_key: string;
  url?: string | null;
  status: string;
  resolution?: string | null;
  decision?: DeploymentTicketDecision | null;
}

export interface DeploymentRequestListFilters {
  status?: QueryStatus;
  pipeline_id?: string;
  /** Environment name, matched case-insensitively. */
  environment?: string;
  /** Exact version match. */
  version?: string;
  submitted_by?: string;
  from?: string;
  to?: string;
  /** Only the requests that link this query request (#1035). */
  query_request_id?: string;
  page?: number;
  size?: number;
}

export interface DeploymentReviewItem {
  deployment_request_id: string;
  pipeline_id: string;
  pipeline_name: string | null;
  environment_id: string;
  environment_name: string | null;
  submitted_by_user_id: string;
  /** The human an API-key submitter acted for (#874); null for a human submission. */
  on_behalf_of_user_id?: string | null;
  version: string;
  commit_sha: string | null;
  run_url: string | null;
  justification: string | null;
  ai_analysis_id: string | null;
  ai_risk_level: RiskLevel | null;
  ai_risk_score: number | null;
  ai_summary: string | null;
  current_stage: number;
  required_approvals: number;
  scheduled_for: string | null;
  created_at: string;
}

export type DeploymentReviewPage = PageEnvelope<DeploymentReviewItem>;

export interface DeploymentDecisionResult {
  decision_id: string | null;
  decision: ReviewDecisionType;
  resulting_status: QueryStatus;
  duplicate: boolean;
}

export interface DeploymentRollbackReview {
  id: string;
  deployment_request_id: string;
  pipeline_id: string;
  environment_id: string;
  submitted_by: string;
  outcome_detail: string | null;
  status: DeploymentRollbackReviewStatus;
  reviewed_by: string | null;
  review_comment: string | null;
  reviewed_at: string | null;
  created_at: string;
}

export type DeploymentRollbackReviewPage = PageEnvelope<DeploymentRollbackReview>;

export interface DeploymentGateStatus {
  request_id: string;
  status: QueryStatus;
  releasable: boolean;
  approvals: { required: number; granted: number };
  decisions: DeploymentDecision[];
  frozen: boolean;
  freeze_reason: string | null;
  scheduled_for: string | null;
  ai_risk_level: RiskLevel | null;
  /** Mirrors the environment's flag (#993). */
  change_ticket_required?: boolean;
  /** The ticket the gate judged by; absent when none is linked (#993). */
  change_ticket?: DeploymentTicketRef | null;
  /** Post-deployment verification state (#1025); never feeds `releasable`. */
  verification_status?: VerificationStatus;
  verification_detail?: string | null;
  /** Every linked query request is APPROVED or EXECUTED (#1032) — one of the gate's conjuncts. */
  linked_queries_ready?: boolean;
  /** The request's linked query requests in trigger order, read live (#1032). */
  linked_queries?: DeploymentLinkedQuery[];
}

// ─── Deployment version inventory & drift (#742 API, #743 UI) ───

/** The environment projection embedded in a matrix row — a subset of DeploymentEnvironment. */
export interface DeploymentVersionEnvironmentRef {
  id: string;
  name: string;
  tags: string[];
  sort_order: number;
}

/**
 * Never null on the wire — the server always emits the block, and `drifted` is a Java
 * primitive so it is always present. Only the inner quantities go null.
 */
export interface DeploymentVersionDrift {
  /** Null when the pipeline has no qualifying latest (every tracker row FAILED/ROLLED_BACK). */
  latest_version: string | null;
  latest_deployed_at: string | null;
  drifted: boolean;
  /** Null when the row has no `deployed_at` or there is no qualifying latest; 0 when not drifted. */
  days_behind: number | null;
  /** Null when the row has no `deployed_at`; 0 when not drifted. */
  deployments_behind: number | null;
}

export interface DeploymentEnvironmentVersion {
  pipeline_id: string;
  pipeline_name: string;
  environment: DeploymentVersionEnvironmentRef;
  /** Null on a never-deployed environment, or after consecutive rollbacks exhausted `previous`. */
  current_version: string | null;
  current_request_id: string | null;
  deployed_at: string | null;
  previous_version: string | null;
  last_outcome: DeploymentOutcome | null;
  drift: DeploymentVersionDrift;
}

export type DeploymentEnvironmentVersionPage = PageEnvelope<DeploymentEnvironmentVersion>;

export interface DeploymentVersionHistoryEntry {
  request_id: string;
  version: string;
  status: QueryStatus;
  outcome: DeploymentOutcome | null;
  outcome_reported_at: string | null;
  submitted_by: string;
  submission_reason: SubmissionReason;
  commit_sha: string | null;
  run_url: string | null;
  created_at: string;
  /** Null for requests that never reached EXECUTED. */
  executed_at: string | null;
}

export type DeploymentVersionHistoryPage = PageEnvelope<DeploymentVersionHistoryEntry>;

// ── Release update check (#836) ────────────────────────────────────────────────
export type UpdateCheckStatus = 'UNKNOWN' | 'UP_TO_DATE' | 'UPDATE_AVAILABLE';

export interface UpdateStatus {
  /** The running backend build; absent only when build metadata is missing (a non-packaged dev run). */
  current_version?: string | null;
  /** From the published manifest; absent unless the last check succeeded (the API omits nulls). */
  latest_version?: string | null;
  update_available: boolean;
  changelog_url?: string | null;
  /** Time of the last check attempt, success or failure; absent before the first one. */
  checked_at?: string | null;
  status: UpdateCheckStatus;
}

// ── In-app documentation help chat (AF-906, epic #899) ────────────────────────

/**
 * One documentation section an answer cited. The **only** place a help-chat link may come from:
 * `url` was resolved server-side from the chunk the model was actually given, never parsed out of
 * the answer text (epic #899 decision 6).
 */
export interface HelpChatCitation {
  index: number;
  chunk_id: string;
  title: string;
  section: string;
  anchor: string;
  url: string;
}

export type HelpChatRole = 'USER' | 'ASSISTANT';

/**
 * One stored message. `content` is plain text and must be rendered as plain text — no markup, no
 * URL auto-linking. Null fields are omitted by the API rather than sent as `null`, so a user
 * message carries no `corpus_version` and no `latency_ms`.
 */
export interface HelpChatMessage {
  id: string;
  role: HelpChatRole;
  content: string;
  citations: HelpChatCitation[];
  corpus_version?: string | null;
  latency_ms?: number | null;
  created_at: string;
}

export interface HelpChatSession {
  id: string;
  /** Derived from the first question; `""` for a session never used. */
  title: string;
  message_count: number;
  last_message_at?: string | null;
  created_at: string;
}

export interface HelpChatConversation {
  session: HelpChatSession;
  messages: HelpChatMessage[];
}

export interface HelpChatTurn {
  session: HelpChatSession;
  user_message: HelpChatMessage;
  assistant_message: HelpChatMessage;
}

/** Whether the assistant can answer for the caller's organization. Never says *why* it cannot. */
export interface HelpAgentAvailability {
  enabled: boolean;
  /** `false` is the supported degraded mode: answers come from the quick reference and cite nothing. */
  retrieval_active: boolean;
  corpus_version: string;
  chunk_count: number;
}

export interface AskHelpChatInput {
  question: string;
  /** A human **label** for the screen the user is on ("Review queue"), never a URL. */
  route_name?: string;
}

/** Admin-only help-agent settings. `id` is null for an organization that has never saved a row. */
export interface HelpAgentConfig {
  id: string | null;
  organization_id: string;
  enabled: boolean;
  ai_config_id?: string | null;
  retrieval_enabled: boolean;
  top_k: number;
  similarity_threshold: number;
  max_history_turns: number;
  max_question_chars: number;
  send_user_context: boolean;
  retention_days: number;
  per_user_requests_per_minute: number;
  indexed_corpus_version?: string | null;
  indexed_at?: string | null;
  /** Localized ingestion failure written by the indexer; absent when the last pass succeeded. */
  index_error?: string | null;
  created_at?: string | null;
  updated_at?: string | null;
}

export interface UpdateHelpAgentConfigInput {
  enabled?: boolean;
  ai_config_id?: string | null;
  /** The only way to unbind: a `null` `ai_config_id` means "unchanged" on a partial update. */
  clear_ai_config?: boolean;
  retrieval_enabled?: boolean;
  top_k?: number;
  similarity_threshold?: number;
  max_history_turns?: number;
  max_question_chars?: number;
  send_user_context?: boolean;
  retention_days?: number;
  per_user_requests_per_minute?: number;
}

export interface HelpAgentTestResult {
  status: 'OK' | 'ERROR';
  detail: string;
  embedding_dimensions?: number | null;
}

// ── Schema change governance (epic #870, UI #883) ───────────────────────────

export type SchemaChangeSetStatus = 'DRAFT' | 'ACTIVE' | 'ARCHIVED';

export type SchemaChangePromotionStatus =
  | 'PENDING'
  | 'IN_REVIEW'
  | 'APPROVED'
  | 'APPLIED'
  | 'FAILED'
  | 'PARTIALLY_APPLIED'
  | 'CANCELLED';

export interface SchemaChangeSetStatement {
  id: string;
  sequence_order: number;
  sql_text: string;
  /** `OTHER` covers what the gate admits beyond DDL — `COMMENT ON`, `GRANT`, `ALTER TYPE … ADD VALUE`. */
  query_type: QueryType | 'OTHER';
  created_at: string;
}

/** A deterministic-SQL-review finding on one statement of a change set, against one target. */
export interface SchemaChangeStatementFinding {
  statement_index: number;
  datasource_id: string;
  rule_id: string;
  severity: SqlReviewFindingSeverity;
  line_number?: number;
  message: string;
}

export interface SchemaChangeSet {
  id: string;
  pipeline_id: string;
  name: string;
  description?: string | null;
  status: SchemaChangeSetStatus;
  statements_checksum?: string | null;
  created_by?: string | null;
  created_at: string;
  updated_at: string;
  statements: SchemaChangeSetStatement[];
  /** WARN findings of the write that produced this response; always empty on reads. */
  review_warnings?: SchemaChangeStatementFinding[];
}

export type SchemaChangeSetPage = PageEnvelope<SchemaChangeSet>;

export interface CreateSchemaChangeSetInput {
  pipeline_id: string;
  name: string;
  description?: string | null;
  statements?: { sql_text: string }[];
}

export interface UpdateSchemaChangeSetInput {
  name?: string;
  description?: string;
  status?: SchemaChangeSetStatus;
}

export interface SchemaChangePromotion {
  id: string;
  change_set_id: string;
  environment_id: string;
  environment_name?: string | null;
  datasource_id: string;
  request_group_id?: string | null;
  status: SchemaChangePromotionStatus;
  statements_checksum: string;
  promoted_by: string;
  submitted_at: string;
  applied_at?: string | null;
  error_message?: string | null;
  schema_snapshot?: string | null;
  snapshot_taken_at?: string | null;
}

export interface SchemaChangePipelineEnvironment {
  id: string;
  name: string;
  sort_order: number;
  datasource_id?: string | null;
}

export interface SchemaChangePipeline {
  id: string;
  name: string;
  active: boolean;
  environments: SchemaChangePipelineEnvironment[];
}

export type SchemaChangeLadderRungState = 'APPLIED' | 'IN_PROGRESS' | 'PROMOTABLE' | 'BLOCKED';

export type SchemaChangeLadderBlocker =
  | 'SET_ARCHIVED'
  | 'SET_EMPTY'
  | 'NO_DATASOURCE'
  | 'DATASOURCE_MISSING'
  | 'PARTIALLY_APPLIED'
  | 'LADDER_INVALID'
  | 'LOWER_ENVIRONMENT_NOT_APPLIED'
  | 'FREEZE_ACTIVE';

export interface SchemaChangeLadderRung {
  environment_id: string;
  environment_name: string;
  sort_order: number;
  datasource_id?: string | null;
  latest_promotion?: SchemaChangePromotion | null;
  state: SchemaChangeLadderRungState;
  blocker?: SchemaChangeLadderBlocker | null;
  blocking_environment_id?: string | null;
  blocking_environment_name?: string | null;
  freeze_window_id?: string | null;
  freeze_behavior?: FreezeBehavior | null;
  freeze_reason?: string | null;
}

export interface SchemaChangeLadder {
  change_set_id: string;
  pipeline_id: string;
  rungs: SchemaChangeLadderRung[];
}

export type SchemaDriftBaseline =
  | 'PREVIOUS_ENVIRONMENT'
  | 'BASELINE_ENVIRONMENT'
  | 'PROMOTION_SNAPSHOT';

export type SchemaDriftFindingKind =
  | 'MISSING_IN_TARGET'
  | 'UNEXPECTED_IN_TARGET'
  | 'TYPE_MISMATCH'
  | 'NULLABILITY_MISMATCH'
  | 'PRIMARY_KEY_MISMATCH'
  | 'FOREIGN_KEY_MISMATCH';

export type SchemaDriftFindingStatus = 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED';

export interface SchemaDriftScan {
  id: string;
  pipeline_id: string;
  environment_id: string;
  datasource_id?: string | null;
  baseline: SchemaDriftBaseline;
  started_at: string;
  finished_at?: string | null;
  applicable: boolean;
  findings_count: number;
  partial: boolean;
  /** A stable reason code, optionally followed by `: <cause>` — localized by the UI. */
  error_message?: string | null;
}

export type SchemaDriftScanPage = PageEnvelope<SchemaDriftScan>;

export interface SchemaDriftFinding {
  id: string;
  scan_id: string;
  environment_id: string;
  object_path: string;
  finding_kind: SchemaDriftFindingKind;
  expected_value?: string | null;
  actual_value?: string | null;
  status: SchemaDriftFindingStatus;
  first_detected_at: string;
  last_seen_at: string;
  resolved_at?: string | null;
}

export type SchemaDriftFindingPage = PageEnvelope<SchemaDriftFinding>;

// Network zones (#1423)

/** A datasource environment, or UNSET for a datasource with no environment. */
export type NetworkZoneEnvironment = DatasourceEnvironment | 'UNSET';

export interface NetworkZone {
  name: string;
  cidrs: string[];
  environments: NetworkZoneEnvironment[];
}

/** Accepted settings worth a look (#1539); localised client-side by `code`. */
export interface NetworkZoneSettingsWarning {
  /** A trusted-proxy block wider than IPv4 /8 or IPv6 /32. */
  code: 'TRUSTED_PROXY_BROAD';
  value: string;
}

export interface NetworkZoneSettings {
  enabled: boolean;
  restrict_admins: boolean;
  trusted_proxies: string[];
  zones: NetworkZone[];
  unmatched_environments: NetworkZoneEnvironment[];
  updated_at?: string | null;
  /** Optimistic-lock token: send back what was read; a stale one answers 409. */
  version?: number | null;
  /** Response only: warnings about the saved settings. */
  warnings?: NetworkZoneSettingsWarning[];
}

export interface NetworkZoneStatus {
  enabled: boolean;
  restricted: boolean;
  /** The TCP peer — only for NETWORK_ZONE_MANAGE holders. */
  remote_address?: string | null;
  /** The classified address — only for NETWORK_ZONE_MANAGE holders, absent when the peer cannot be read. */
  client_ip?: string | null;
  /** The matched zone — absent (omitted) when none matched or the classification is not shown. */
  zone?: string | null;
  allowed_environments: NetworkZoneEnvironment[];
  /** True when an X-Forwarded-For header arrived from a peer that is not a trusted proxy (managers only). */
  forwarded_for_ignored?: boolean | null;
}

// Data change ledger (#1656): the row values an UPDATE or DELETE changed.

export interface ChangeLedgerSettings {
  datasource_id: string;
  /** Whether the datasource's engine can be recorded at all. */
  supported: boolean;
  enabled: boolean;
  max_rows: number;
  retention_days: number;
  reject_unrecordable: boolean;
  updated_at?: string | null;
  /** Optimistic-lock token: send back what was read; a stale one answers 409. */
  version?: number | null;
}

export type UpdateChangeLedgerSettingsInput = Pick<
  ChangeLedgerSettings,
  'enabled' | 'max_rows' | 'retention_days' | 'reject_unrecordable' | 'version'
>;

/** One table, as its name was written in the SQL, with the recorded values it still has. */
export interface RecordedValuesTable {
  table_name: string;
  entries: number;
  rows: number;
  first_captured_at: string;
  last_captured_at: string;
}

export interface RecordedValuesFilter {
  from?: string;
  to?: string;
  query_request_id?: string;
}

/** An omitted filter does not narrow the purge: with none, it is the whole datasource. */
export interface PurgeRecordedValuesInput extends RecordedValuesFilter {
  tables?: string[];
  reason: string;
}

export interface PurgeRecordedValuesResult {
  purged_entries: number;
  purged_rows: number;
}

export type DataChangeOperation = 'UPDATE' | 'DELETE';
export type DataChangeAfterState = 'RECORDED' | 'NO_PRIMARY_KEY' | 'PRIMARY_KEY_CHANGED' | 'DELETED';
export type DataChangeUnrecordedReason =
  | 'UNSUPPORTED_STATEMENT'
  | 'UNSTABLE_ROWS'
  | 'NO_TRANSACTIONS'
  | 'UPSERT'
  | 'REQUEST_GROUP'
  | 'TOO_MANY_ROWS'
  | 'TOO_LARGE'
  | 'ROWS_DIFFER'
  | 'READ_FAILED';
export type DataChangeEntryState = 'PENDING' | 'COMMITTED';

export interface DataChangeEntry {
  id: string;
  statement_index: number;
  table_name: string;
  operation: DataChangeOperation;
  row_count: number;
  primary_key_columns: string[];
  /** Absent when the statement was not recorded; `unrecorded_reason` then says why. */
  after_state?: DataChangeAfterState | null;
  unrecorded_reason?: DataChangeUnrecordedReason | null;
  /** PENDING: AccessFlow could not confirm that the change was committed. */
  state: DataChangeEntryState;
  captured_at: string;
  expires_at: string;
  /** When an admin deleted the values early; absent while they are kept. */
  purged_at?: string | null;
}

export interface DataChangeLog {
  /** Whether the caller may also read the row values. */
  values_readable: boolean;
  entries: DataChangeEntry[];
}

export interface DataChangeColumn {
  name: string;
  primary_key: boolean;
  masked: boolean;
}

export interface DataChangeRow {
  before: (string | null)[];
  /** Absent when the row has no recorded values afterwards. */
  after?: (string | null)[] | null;
  changed: boolean[];
}

export interface DataChangeRowsPage {
  entry: DataChangeEntry;
  columns: DataChangeColumn[];
  rows: DataChangeRow[];
  /** How many of the statement's rows the caller can page through; a row limit can lower it. */
  readable_rows: number;
  /** The page ends early because the submitter's data budget covers no more rows. */
  cut_by_budget: boolean;
  page: number;
  size: number;
}
