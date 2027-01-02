import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import type { ComponentType } from 'react';
import type { InternalAxiosRequestConfig } from 'axios';
import '@/i18n';
import { apiClient } from '@/api/client';

/** Settings pages that show only a message, without their header, when they cannot be read. */
const PAGES: [string, string, () => Promise<ComponentType>][] = [
  ['OAuth2', 'OAuth providers', async () => (await import('@/pages/admin/OAuth2ConfigPage')).OAuth2ConfigPage],
  ['Langfuse', 'Langfuse', async () => (await import('@/pages/admin/LangfuseConfigPage')).LangfuseConfigPage],
  ['domains', 'Governance domains', async () => (await import('@/pages/admin/GovernanceDomainsPage')).GovernanceDomainsPage],
  ['help agent', 'Help assistant', async () => (await import('@/pages/admin/HelpAgentConfigPage')).HelpAgentConfigPage],
  ['Slack', 'Slack', async () => (await import('@/pages/admin/SlackConfigPage')).SlackConfigPage],
  ['SAML', 'SAML / SSO', async () => (await import('@/pages/admin/SamlConfigPage')).SamlConfigPage],
  ['network zones', 'Network zones', async () => (await import('@/pages/admin/NetworkZonesPage')).NetworkZonesPage],
  ['languages', 'Languages', async () => (await import('@/pages/admin/LanguagesConfigPage')).LanguagesConfigPage],
  ['SCIM', 'SCIM', async () => (await import('@/pages/admin/ScimConfigPage')).ScimConfigPage],
];

const realAdapter = apiClient.defaults.adapter;

function show(Page: ComponentType) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <App>
        <MemoryRouter>
          <Page />
        </MemoryRouter>
      </App>
    </QueryClientProvider>,
  );
}

describe('a page that shows only a message still names the tab (#1513)', () => {
  beforeEach(() => {
    apiClient.defaults.adapter = () => Promise.reject(new Error('down'));
  });
  afterEach(() => {
    apiClient.defaults.adapter = realAdapter;
  });

  it.each(PAGES)('%s settings that cannot be read', async (_name, title, load) => {
    show(await load());
    await waitFor(() => expect(document.querySelector('.ant-skeleton')).toBeNull());
    expect(screen.queryByRole('heading', { level: 1 })).toBeNull();
    expect(document.title).toContain(title);
    expect(document.title).toMatch(/ · AccessFlow$/);
  });

  it('the API editor without a connector', async () => {
    apiClient.defaults.adapter = (config: InternalAxiosRequestConfig) =>
      Promise.resolve({ data: { content: [] }, status: 200, statusText: 'OK', headers: {}, config });
    show((await import('@/pages/apigov/ApiEditorPage')).default);
    await screen.findByText(/no api connectors/i);
    expect(document.title).toMatch(/^API editor · AccessFlow$/i);
  });
});
