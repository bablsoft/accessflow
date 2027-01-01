import { describe, expect, it, vi, beforeEach } from 'vitest';

const { get, post, put, del } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  del: vi.fn(),
}));

vi.mock('./client', () => ({
  apiClient: { get, post, put, delete: del },
}));

import * as adminApi from './admin';

const userFixture = {
  id: 'u-1',
  email: 'alice@example.com',
  display_name: 'Alice',
  role: 'ANALYST' as const,
  role_id: 'r-analyst',
  role_name: 'ANALYST',
  auth_provider: 'LOCAL' as const,
  active: true,
  last_login_at: '2026-05-04T09:00:00Z',
  created_at: '2026-01-15T10:00:00Z',
};

const channelFixture = {
  id: 'ch-1',
  organization_id: 'org-1',
  channel_type: 'WEBHOOK' as const,
  name: 'Eng',
  active: true,
  config: { url: 'https://hooks.example.com', secret: '********' },
  created_at: '2026-05-01T00:00:00Z',
};

describe('api/admin', () => {
  beforeEach(() => {
    get.mockReset();
    post.mockReset();
    put.mockReset();
    del.mockReset();
  });

  // ── Users ─────────────────────────────────────────────────────────────────
  it('listUsers GETs /admin/users with pagination params', async () => {
    get.mockResolvedValueOnce({
      data: { content: [userFixture], page: 0, size: 20, total_elements: 1, total_pages: 1 },
    });
    const result = await adminApi.listUsers({ page: 0, size: 20, sort: 'email,asc' });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users', {
      params: { page: 0, size: 20, sort: 'email,asc' },
    });
    expect(result.content[0]?.email).toBe('alice@example.com');
  });

  it('listUsers forwards the principal-type filter', async () => {
    get.mockResolvedValueOnce({
      data: { content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 },
    });
    await adminApi.listUsers({ size: 100, principal_type: 'HUMAN' });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users', {
      params: { size: 100, principal_type: 'HUMAN' },
    });
  });

  it('listUsers forwards q', async () => {
    get.mockResolvedValueOnce({ data: { content: [] } });
    await adminApi.listUsers({ q: 'alice', size: 5 });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users', { params: { q: 'alice', size: 5 } });
  });

  it('listUsers omits unset params', async () => {
    get.mockResolvedValueOnce({
      data: { content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 },
    });
    await adminApi.listUsers();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users', { params: {} });
  });

  it('listUserOptions GETs /admin/users/options and unwraps the users array', async () => {
    const option = { id: 'u-1', email: 'alice@example.com', principal_type: 'HUMAN' };
    get.mockResolvedValueOnce({ data: { users: [option] } });
    expect(await adminApi.listUserOptions()).toEqual([option]);
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users/options');
  });

  it('createUser POSTs the body to /admin/users', async () => {
    post.mockResolvedValueOnce({ data: userFixture });
    await adminApi.createUser({
      email: 'new@example.com',
      password: 'a-strong-password',
      display_name: 'New',
      role_id: 'r-analyst',
    });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/users', {
      email: 'new@example.com',
      password: 'a-strong-password',
      display_name: 'New',
      role_id: 'r-analyst',
    });
  });

  it('updateUser PUTs /admin/users/{id} with the body', async () => {
    put.mockResolvedValueOnce({ data: userFixture });
    await adminApi.updateUser('u-1', { role_id: 'r-reviewer' });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/users/u-1', { role_id: 'r-reviewer' });
  });

  it('getUserAttributes GETs /admin/users/{id}/attributes and unwraps the map', async () => {
    get.mockResolvedValueOnce({ data: { attributes: { region: 'EU' } } });
    const result = await adminApi.getUserAttributes('u-1');
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users/u-1/attributes');
    expect(result).toEqual({ region: 'EU' });
  });

  it('deactivateUser DELETEs /admin/users/{id}', async () => {
    del.mockResolvedValueOnce({ data: undefined });
    await adminApi.deactivateUser('u-1');
    expect(del).toHaveBeenCalledWith('/api/v1/admin/users/u-1');
  });

  // ── Audit log ─────────────────────────────────────────────────────────────
  it('listAuditEvents passes filter params with the correct query keys', async () => {
    get.mockResolvedValueOnce({
      data: { content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 },
    });
    await adminApi.listAuditEvents({
      actor_id: 'u-1',
      on_behalf_of_user_id: 'u-2',
      application_name: 'reporting',
      action: 'USER_LOGIN',
      resource_type: 'user',
      resource_id: 'r-1',
      from: '2026-05-01T00:00:00Z',
      to: '2026-05-08T00:00:00Z',
      page: 1,
      size: 50,
      sort: 'createdAt,DESC',
    });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/audit-log', {
      params: {
        actorId: 'u-1',
        onBehalfOfUserId: 'u-2',
        applicationName: 'reporting',
        action: 'USER_LOGIN',
        resourceType: 'user',
        resourceId: 'r-1',
        from: '2026-05-01T00:00:00Z',
        to: '2026-05-08T00:00:00Z',
        page: 1,
        size: 50,
        sort: 'createdAt,DESC',
      },
    });
  });

  it('verifyAuditChain GETs /admin/audit-log/verify without params by default', async () => {
    get.mockResolvedValueOnce({
      data: {
        ok: true,
        rows_checked: 42,
        first_bad_row_id: null,
        first_bad_created_at: null,
        first_bad_reason: null,
      },
    });
    const result = await adminApi.verifyAuditChain();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/audit-log/verify', { params: {} });
    expect(result.ok).toBe(true);
    expect(result.rows_checked).toBe(42);
  });

  it('verifyAuditChain forwards from/to filters', async () => {
    get.mockResolvedValueOnce({
      data: {
        ok: false,
        rows_checked: 7,
        first_bad_row_id: 'row-7',
        first_bad_created_at: '2026-05-02T00:00:00Z',
        first_bad_reason: 'current_hash_mismatch',
      },
    });
    const result = await adminApi.verifyAuditChain({
      from: '2026-05-01T00:00:00Z',
      to: '2026-05-08T00:00:00Z',
    });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/audit-log/verify', {
      params: {
        from: '2026-05-01T00:00:00Z',
        to: '2026-05-08T00:00:00Z',
      },
    });
    expect(result.ok).toBe(false);
    expect(result.first_bad_reason).toBe('current_hash_mismatch');
  });

  it('exportAuditLogCsv requests blob from /export.csv and parses headers', async () => {
    const blob = new Blob(['timestamp,organization_id\r\n'], { type: 'text/csv' });
    get.mockResolvedValueOnce({
      data: blob,
      headers: {
        'content-disposition': 'attachment; filename="audit-log-20260527-120000.csv"',
        'x-accessflow-export-truncated': 'false',
      },
    });

    const result = await adminApi.exportAuditLogCsv({
      actor_id: 'u-1',
      on_behalf_of_user_id: 'u-2',
      application_name: 'reporting',
      action: 'USER_LOGIN',
      resource_type: 'user',
      resource_id: 'r-1',
      from: '2026-05-01T00:00:00Z',
      to: '2026-05-08T00:00:00Z',
      // Pagination keys are dropped by the export caller.
      page: 3,
      size: 50,
      sort: 'createdAt,DESC',
    });

    expect(get).toHaveBeenCalledWith('/api/v1/admin/audit-log/export.csv', {
      params: {
        actorId: 'u-1',
        onBehalfOfUserId: 'u-2',
        applicationName: 'reporting',
        action: 'USER_LOGIN',
        resourceType: 'user',
        resourceId: 'r-1',
        from: '2026-05-01T00:00:00Z',
        to: '2026-05-08T00:00:00Z',
      },
      responseType: 'blob',
    });
    expect(result.blob).toBe(blob);
    expect(result.filename).toBe('audit-log-20260527-120000.csv');
    expect(result.truncated).toBe(false);
  });

  it('exportAuditLogCsv flags truncated responses and falls back to a default filename', async () => {
    const blob = new Blob(['timestamp\r\n'], { type: 'text/csv' });
    get.mockResolvedValueOnce({
      data: blob,
      headers: {
        'x-accessflow-export-truncated': 'TRUE',
      },
    });

    const result = await adminApi.exportAuditLogCsv();

    expect(get).toHaveBeenCalledWith('/api/v1/admin/audit-log/export.csv', {
      params: {},
      responseType: 'blob',
    });
    expect(result.truncated).toBe(true);
    expect(result.filename).toMatch(/^audit-log-\d{8}-\d{6}\.csv$/);
  });

  // ── Notification channels ────────────────────────────────────────────────
  it('listChannels GETs /admin/notification-channels', async () => {
    get.mockResolvedValueOnce({ data: [channelFixture] });
    const result = await adminApi.listChannels();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/notification-channels');
    expect(result).toHaveLength(1);
  });

  it('createChannel POSTs the body', async () => {
    post.mockResolvedValueOnce({ data: channelFixture });
    await adminApi.createChannel({
      name: 'Eng',
      channel_type: 'WEBHOOK',
      config: { url: 'https://hooks.example.com', secret: 'topsecret' },
    });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/notification-channels', {
      name: 'Eng',
      channel_type: 'WEBHOOK',
      config: { url: 'https://hooks.example.com', secret: 'topsecret' },
    });
  });

  it('updateChannel PUTs /admin/notification-channels/{id}', async () => {
    put.mockResolvedValueOnce({ data: channelFixture });
    await adminApi.updateChannel('ch-1', { name: 'Eng v2' });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/notification-channels/ch-1', {
      name: 'Eng v2',
    });
  });

  it('testChannel POSTs to /test with the optional email body', async () => {
    post.mockResolvedValueOnce({ data: { status: 'OK', detail: 'sent' } });
    await adminApi.testChannel('ch-1', { email: 'ops@example.com' });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/notification-channels/ch-1/test', {
      email: 'ops@example.com',
    });
  });

  // ── AI configs ────────────────────────────────────────────────────────────
  it('listAiConfigs GETs /admin/ai-configs', async () => {
    get.mockResolvedValueOnce({ data: [] });
    await adminApi.listAiConfigs();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/ai-configs');
  });

  it('getAiConfig GETs /admin/ai-configs/{id}', async () => {
    get.mockResolvedValueOnce({ data: { id: 'a-1', provider: 'ANTHROPIC' } });
    await adminApi.getAiConfig('a-1');
    expect(get).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1');
  });

  it('createAiConfig POSTs to /admin/ai-configs', async () => {
    post.mockResolvedValueOnce({ data: { id: 'a-1' } });
    await adminApi.createAiConfig({
      name: 'Prod',
      provider: 'ANTHROPIC',
      model: 'claude-sonnet-4-20250514',
      api_key: 'sk-test',
    });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/ai-configs', {
      name: 'Prod',
      provider: 'ANTHROPIC',
      model: 'claude-sonnet-4-20250514',
      api_key: 'sk-test',
    });
  });

  it('updateAiConfig PUTs the body', async () => {
    put.mockResolvedValueOnce({ data: { id: 'a-1', provider: 'OPENAI' } });
    await adminApi.updateAiConfig('a-1', { provider: 'OPENAI', model: 'gpt-4o' });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1', {
      provider: 'OPENAI',
      model: 'gpt-4o',
    });
  });

  it('deleteAiConfig DELETEs /admin/ai-configs/{id}', async () => {
    del.mockResolvedValueOnce({ data: undefined });
    await adminApi.deleteAiConfig('a-1');
    expect(del).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1');
  });

  it('testAiConfig POSTs /admin/ai-configs/{id}/test', async () => {
    post.mockResolvedValueOnce({ data: { status: 'OK', detail: 'ok' } });
    await adminApi.testAiConfig('a-1');
    expect(post).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1/test');
  });

  it('testRag POSTs /admin/ai-configs/{id}/rag/test', async () => {
    post.mockResolvedValueOnce({ data: { status: 'OK', detail: 'ok', embedding_dimensions: 1536 } });
    const result = await adminApi.testRag('a-1');
    expect(post).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1/rag/test');
    expect(result.embedding_dimensions).toBe(1536);
  });

  it('listKnowledgeDocuments GETs the knowledge-documents collection', async () => {
    get.mockResolvedValueOnce({ data: [] });
    await adminApi.listKnowledgeDocuments('a-1');
    expect(get).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1/knowledge-documents');
  });

  it('createKnowledgeDocument POSTs the document body', async () => {
    post.mockResolvedValueOnce({ data: { id: 'd-1' } });
    await adminApi.createKnowledgeDocument('a-1', { title: 'Policy', content: 'No PII.' });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1/knowledge-documents', {
      title: 'Policy',
      content: 'No PII.',
    });
  });

  it('deleteKnowledgeDocument DELETEs the document', async () => {
    del.mockResolvedValueOnce({ data: undefined });
    await adminApi.deleteKnowledgeDocument('a-1', 'd-1');
    expect(del).toHaveBeenCalledWith('/api/v1/admin/ai-configs/a-1/knowledge-documents/d-1');
  });

  // ── SAML config ───────────────────────────────────────────────────────────
  it('getSamlConfig GETs /admin/saml-config', async () => {
    get.mockResolvedValueOnce({ data: { active: false } });
    await adminApi.getSamlConfig();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/saml-config');
  });

  it('updateSamlConfig PUTs the body', async () => {
    put.mockResolvedValueOnce({ data: { active: true } });
    await adminApi.updateSamlConfig({ active: true });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/saml-config', { active: true });
  });

  // ── SCIM config + tokens (#621) ───────────────────────────────────────────
  it('getScimConfig GETs /admin/scim-config', async () => {
    get.mockResolvedValueOnce({ data: { enabled: false } });
    await adminApi.getScimConfig();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/scim-config');
  });

  it('updateScimConfig PUTs the body', async () => {
    put.mockResolvedValueOnce({ data: { enabled: true } });
    await adminApi.updateScimConfig({ enabled: true, attr_email: 'userName' });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/scim-config', {
      enabled: true,
      attr_email: 'userName',
    });
  });

  it('listScimTokens GETs /admin/scim/tokens', async () => {
    get.mockResolvedValueOnce({ data: [] });
    await adminApi.listScimTokens();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/scim/tokens');
  });

  it('createScimToken POSTs the name', async () => {
    post.mockResolvedValueOnce({ data: { raw_token: 'af_scim_x' } });
    await adminApi.createScimToken({ name: 'okta-prod' });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/scim/tokens', { name: 'okta-prod' });
  });

  it('revokeScimToken DELETEs by id', async () => {
    del.mockResolvedValueOnce({});
    await adminApi.revokeScimToken('token-1');
    expect(del).toHaveBeenCalledWith('/api/v1/admin/scim/tokens/token-1');
  });

  // ── Langfuse config ───────────────────────────────────────────────────────
  it('getLangfuseConfig GETs /admin/langfuse-config', async () => {
    get.mockResolvedValueOnce({ data: { enabled: false } });
    await adminApi.getLangfuseConfig();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/langfuse-config');
  });

  it('updateLangfuseConfig PUTs the body', async () => {
    put.mockResolvedValueOnce({ data: { enabled: true } });
    await adminApi.updateLangfuseConfig({ enabled: true, tracing_enabled: true });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/langfuse-config', {
      enabled: true,
      tracing_enabled: true,
    });
  });

  it('testLangfuseConfig POSTs /admin/langfuse-config/test', async () => {
    post.mockResolvedValueOnce({ data: { status: 'OK', message: 'connected' } });
    const result = await adminApi.testLangfuseConfig();
    expect(post).toHaveBeenCalledWith('/api/v1/admin/langfuse-config/test');
    expect(result.status).toBe('OK');
  });

  // ── OAuth2 config ─────────────────────────────────────────────────────────
  it('listOAuth2Configs GETs /admin/oauth2-config', async () => {
    get.mockResolvedValueOnce({ data: [] });
    await adminApi.listOAuth2Configs();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/oauth2-config');
  });

  it('getOAuth2Config GETs /admin/oauth2-config/{provider}', async () => {
    get.mockResolvedValueOnce({ data: { provider: 'GOOGLE' } });
    await adminApi.getOAuth2Config('GOOGLE');
    expect(get).toHaveBeenCalledWith('/api/v1/admin/oauth2-config/GOOGLE');
  });

  it('updateOAuth2Config PUTs the body to the provider path', async () => {
    put.mockResolvedValueOnce({ data: { provider: 'GITHUB' } });
    await adminApi.updateOAuth2Config('GITHUB', {
      client_id: 'c',
      client_secret: 's',
      default_role: 'ANALYST',
      active: true,
    });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/oauth2-config/GITHUB', {
      client_id: 'c',
      client_secret: 's',
      default_role: 'ANALYST',
      active: true,
    });
  });

  it('deleteOAuth2Config DELETEs the provider path', async () => {
    del.mockResolvedValueOnce({ data: undefined });
    await adminApi.deleteOAuth2Config('GITLAB');
    expect(del).toHaveBeenCalledWith('/api/v1/admin/oauth2-config/GITLAB');
  });

  it('oauth2ConfigKeys produce stable factory output', () => {
    expect(adminApi.oauth2ConfigKeys.all).toEqual(['oauth2Config']);
    expect(adminApi.oauth2ConfigKeys.list()).toEqual(['oauth2Config', 'list']);
    expect(adminApi.oauth2ConfigKeys.detail('MICROSOFT')).toEqual([
      'oauth2Config', 'detail', 'MICROSOFT',
    ]);
  });

  // ── Key factories ────────────────────────────────────────────────────────
  it('userKeys produce stable factory output', () => {
    expect(adminApi.userKeys.all).toEqual(['users']);
    expect(adminApi.userKeys.lists()).toEqual(['users', 'list']);
    expect(adminApi.userKeys.list({ page: 0 })).toEqual(['users', 'list', { page: 0 }]);
    expect(adminApi.userKeys.detail('u-1')).toEqual(['users', 'detail', 'u-1']);
    expect(adminApi.userKeys.options()).toEqual(['users', 'options']);
  });

  it('auditKeys produce stable factory output', () => {
    expect(adminApi.auditKeys.all).toEqual(['audit']);
    expect(adminApi.auditKeys.list({ action: 'X' })).toEqual([
      'audit', 'list', { action: 'X' },
    ]);
  });

  it('notificationChannelKeys produce stable factory output', () => {
    expect(adminApi.notificationChannelKeys.all).toEqual(['notificationChannels']);
    expect(adminApi.notificationChannelKeys.detail('ch-1')).toEqual([
      'notificationChannels', 'detail', 'ch-1',
    ]);
  });

  it('aiConfigKeys / samlConfigKeys produce stable factory output', () => {
    expect(adminApi.aiConfigKeys.all).toEqual(['aiConfig']);
    expect(adminApi.aiConfigKeys.lists()).toEqual(['aiConfig', 'list']);
    expect(adminApi.aiConfigKeys.detail('a-1')).toEqual(['aiConfig', 'detail', 'a-1']);
    expect(adminApi.samlConfigKeys.current()).toEqual(['samlConfig', 'current']);
  });

  // ── Setup progress ──────────────────────────────────────────────────────
  it('getSetupProgress GETs /admin/setup-progress', async () => {
    const fixture = {
      datasources_configured: false,
      review_plans_configured: true,
      ai_provider_configured: false,
      governs_apis: true,
      api_connectors_configured: false,
      governs_deployments: false,
      deployment_pipelines_configured: false,
      completed_steps: 1,
      total_steps: 4,
      complete: false,
    };
    get.mockResolvedValueOnce({ data: fixture });
    const result = await adminApi.getSetupProgress();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/setup-progress');
    expect(result).toEqual(fixture);
  });

  // ── Configuration checkup (#1465) ───────────────────────────────────────
  it('getConfigurationCheckup GETs /admin/configuration-checkup', async () => {
    const fixture = {
      evaluated_at: '2026-12-29T09:14:00Z',
      summary: { critical: 0, warning: 0, info: 0 },
      areas: [{ area: 'SAML', configured: false }],
      checks: [],
    };
    get.mockResolvedValueOnce({ data: fixture });
    const result = await adminApi.getConfigurationCheckup();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/configuration-checkup');
    expect(result).toEqual(fixture);
  });

  it('configurationCheckupKeys produce stable factory output', () => {
    expect(adminApi.configurationCheckupKeys.all).toEqual(['configurationCheckup']);
    expect(adminApi.configurationCheckupKeys.current()).toEqual(['configurationCheckup', 'current']);
  });

  // ── Governance domains (#926) ───────────────────────────────────────────
  it('getGovernanceDomains GETs /admin/governance-domains', async () => {
    const fixture = {
      governs_apis: true,
      governs_deployments: false,
      offers_access_requests: true,
      offers_erasure_requests: false,
    };
    get.mockResolvedValueOnce({ data: fixture });
    const result = await adminApi.getGovernanceDomains();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/governance-domains');
    expect(result).toEqual(fixture);
  });

  it('updateGovernanceDomains PUTs all four flags', async () => {
    const body = {
      governs_apis: false,
      governs_deployments: true,
      offers_access_requests: false,
      offers_erasure_requests: true,
    };
    put.mockResolvedValueOnce({ data: body });
    const result = await adminApi.updateGovernanceDomains(body);
    expect(put).toHaveBeenCalledWith('/api/v1/admin/governance-domains', body);
    expect(result).toEqual(body);
  });

  it('governanceDomainKeys produce stable factory output', () => {
    expect(adminApi.governanceDomainKeys.all).toEqual(['governanceDomains']);
    expect(adminApi.governanceDomainKeys.current()).toEqual(['governanceDomains', 'current']);
  });

  it('setupProgressKeys produce stable factory output', () => {
    expect(adminApi.setupProgressKeys.all).toEqual(['setupProgress']);
    expect(adminApi.setupProgressKeys.current()).toEqual(['setupProgress', 'current']);
  });

  // ── System SMTP ───────────────────────────────────────────────────────────
  const smtpFixture = {
    organization_id: 'org-1',
    host: 'smtp.example.com',
    port: 587,
    username: 'user',
    smtp_password: '********',
    tls: true,
    from_address: 'no-reply@example.com',
    from_name: 'AccessFlow',
    updated_at: '2026-05-13T00:00:00Z',
  };

  it('getSystemSmtp GETs /admin/system-smtp and returns body', async () => {
    get.mockResolvedValueOnce({ data: smtpFixture });
    const result = await adminApi.getSystemSmtp();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/system-smtp');
    expect(result?.host).toBe('smtp.example.com');
  });

  it('getSystemSmtp returns null on 404', async () => {
    get.mockRejectedValueOnce({ response: { status: 404 } });
    const result = await adminApi.getSystemSmtp();
    expect(result).toBeNull();
  });

  it('getSystemSmtp rethrows non-404 errors', async () => {
    get.mockRejectedValueOnce({ response: { status: 500 } });
    await expect(adminApi.getSystemSmtp()).rejects.toMatchObject({
      response: { status: 500 },
    });
  });

  it('updateSystemSmtp PUTs the payload', async () => {
    put.mockResolvedValueOnce({ data: smtpFixture });
    await adminApi.updateSystemSmtp({
      host: 'smtp.example.com',
      port: 587,
      tls: true,
      from_address: 'no-reply@example.com',
    });
    expect(put).toHaveBeenCalledWith('/api/v1/admin/system-smtp', {
      host: 'smtp.example.com',
      port: 587,
      tls: true,
      from_address: 'no-reply@example.com',
    });
  });

  it('deleteSystemSmtp DELETEs the endpoint', async () => {
    del.mockResolvedValueOnce({});
    await adminApi.deleteSystemSmtp();
    expect(del).toHaveBeenCalledWith('/api/v1/admin/system-smtp');
  });

  it('testSystemSmtp POSTs to /test with the input', async () => {
    post.mockResolvedValueOnce({});
    await adminApi.testSystemSmtp({ to: 'to@example.com' });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/system-smtp/test', {
      to: 'to@example.com',
    });
  });

  it('testSystemSmtp defaults to empty body when omitted', async () => {
    post.mockResolvedValueOnce({});
    await adminApi.testSystemSmtp();
    expect(post).toHaveBeenCalledWith('/api/v1/admin/system-smtp/test', {});
  });

  it('systemSmtpKeys produce stable factory output', () => {
    expect(adminApi.systemSmtpKeys.all).toEqual(['systemSmtp']);
    expect(adminApi.systemSmtpKeys.current()).toEqual(['systemSmtp', 'current']);
  });

  // ── User invitations ───────────────────────────────────────────────────────
  const invitationFixture = {
    id: 'inv-1',
    organization_id: 'org-1',
    email: 'alice@example.com',
    display_name: 'Alice',
    role: 'ANALYST' as const,
    role_id: 'r-analyst',
    role_name: 'ANALYST',
    groups: [],
    status: 'PENDING' as const,
    expires_at: '2026-05-20T00:00:00Z',
    accepted_at: null,
    revoked_at: null,
    invited_by_user_id: 'u-1',
    created_at: '2026-05-13T00:00:00Z',
  };

  it('listInvitations GETs /admin/users/invitations with paging', async () => {
    get.mockResolvedValueOnce({
      data: { content: [invitationFixture], page: 0, size: 20, total_elements: 1, total_pages: 1 },
    });
    const result = await adminApi.listInvitations({ page: 0, size: 20, sort: 'createdAt,desc' });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users/invitations', {
      params: { page: 0, size: 20, sort: 'createdAt,desc' },
    });
    expect(result.content[0]?.email).toBe('alice@example.com');
  });

  it('listInvitations omits unset params', async () => {
    get.mockResolvedValueOnce({
      data: { content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 },
    });
    await adminApi.listInvitations();
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users/invitations', { params: {} });
  });

  it('listInvitations sends the status and the search text', async () => {
    get.mockResolvedValueOnce({
      data: { content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 },
    });
    await adminApi.listInvitations({ page: 1, size: 20, status: 'EXPIRED', q: 'bob' });
    expect(get).toHaveBeenCalledWith('/api/v1/admin/users/invitations', {
      params: { page: 1, size: 20, status: 'EXPIRED', q: 'bob' },
    });
  });

  it('bulkInvitationAction POSTs the ids and returns the results', async () => {
    const results = [{ invitation_id: 'inv-1', status: 'SUCCESS' }];
    post.mockResolvedValueOnce({ data: { results } });
    await expect(
      adminApi.bulkInvitationAction({ invitation_ids: ['inv-1'], action: 'REVOKE' }),
    ).resolves.toEqual(results);
    expect(post).toHaveBeenCalledWith('/api/v1/admin/users/invitations/bulk-action', {
      invitation_ids: ['inv-1'],
      action: 'REVOKE',
    });
  });

  it('bulkInvite POSTs the batch and returns one result per row', async () => {
    const results = [{ email: 'a@x.io', status: 'INVITED', invitation_id: 'inv-1' }];
    post.mockResolvedValueOnce({ data: { results } });
    const input = { role_id: 'r-analyst', invitations: [{ email: 'a@x.io' }] };
    await expect(adminApi.bulkInvite(input)).resolves.toEqual(results);
    expect(post).toHaveBeenCalledWith('/api/v1/admin/users/invitations/bulk', input);
  });

  it('createInvitation POSTs the payload', async () => {
    post.mockResolvedValueOnce({ data: invitationFixture });
    await adminApi.createInvitation({
      email: 'alice@example.com',
      role_id: 'r-analyst',
    });
    expect(post).toHaveBeenCalledWith('/api/v1/admin/users/invitations', {
      email: 'alice@example.com',
      role_id: 'r-analyst',
    });
  });

  it('resendInvitation POSTs to /resend', async () => {
    post.mockResolvedValueOnce({ data: invitationFixture });
    await adminApi.resendInvitation('inv-1');
    expect(post).toHaveBeenCalledWith('/api/v1/admin/users/invitations/inv-1/resend');
  });

  it('revokeInvitation DELETEs the invitation', async () => {
    del.mockResolvedValueOnce({});
    await adminApi.revokeInvitation('inv-1');
    expect(del).toHaveBeenCalledWith('/api/v1/admin/users/invitations/inv-1');
  });

  it('invitationKeys produce stable factory output', () => {
    expect(adminApi.invitationKeys.all).toEqual(['invitations']);
    expect(adminApi.invitationKeys.lists()).toEqual(['invitations', 'list']);
    expect(adminApi.invitationKeys.list({ page: 0, size: 20 })).toEqual([
      'invitations',
      'list',
      { page: 0, size: 20 },
    ]);
  });

  it('fetchAiAnalysisStats GETs /admin/ai-analyses/stats with all params when provided', async () => {
    get.mockResolvedValue({
      data: { risk_score_over_time: [], top_issue_categories: [], top_submitters: [] },
    });

    await adminApi.fetchAiAnalysisStats({
      from: '2026-05-01T00:00:00Z',
      to: '2026-05-31T00:00:00Z',
      datasource_id: 'ds-1',
    });

    expect(get).toHaveBeenCalledWith('/api/v1/admin/ai-analyses/stats', {
      params: {
        from: '2026-05-01T00:00:00Z',
        to: '2026-05-31T00:00:00Z',
        datasourceId: 'ds-1',
      },
    });
  });

  it('fetchAiAnalysisStats omits unset params and works with no filter at all', async () => {
    get.mockResolvedValue({
      data: { risk_score_over_time: [], top_issue_categories: [], top_submitters: [] },
    });

    await adminApi.fetchAiAnalysisStats();

    expect(get).toHaveBeenCalledWith('/api/v1/admin/ai-analyses/stats', { params: {} });
  });

  it('aiAnalysesKeys produce stable factory output', () => {
    expect(adminApi.aiAnalysesKeys.all).toEqual(['ai-analyses']);
    expect(adminApi.aiAnalysesKeys.stats({ from: 'a', to: 'b', datasource_id: 'ds-1' }))
      .toEqual(['ai-analyses', 'stats', { from: 'a', to: 'b', datasource_id: 'ds-1' }]);
  });
});
