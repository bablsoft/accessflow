import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import { networkError } from '@/mocks/problemError';
import { ProfilePage } from './ProfilePage';

const { getCurrentUserMock } = vi.hoisted(() => ({ getCurrentUserMock: vi.fn() }));

vi.mock('@/api/me', async () => ({
  ...(await vi.importActual<object>('@/api/me')),
  getCurrentUser: getCurrentUserMock,
}));
// Each section has its own test; here only the page around them matters.
vi.mock('./sections/DisplayNameForm', () => ({ DisplayNameForm: () => 'display name form' }));
vi.mock('./sections/ChangePasswordForm', () => ({ ChangePasswordForm: () => 'password form' }));
vi.mock('./sections/TwoFactorSection', () => ({ TwoFactorSection: () => 'two-factor section' }));
vi.mock('./sections/ApiKeysSection', () => ({ ApiKeysSection: () => 'api keys section' }));
vi.mock('./sections/ReviewDelegationSection', () => ({
  ReviewDelegationSection: () => 'delegation section',
}));
vi.mock('./sections/SlackLinkSection', () => ({ SlackLinkSection: () => 'slack section' }));
vi.mock('./sections/NotificationPreferencesSection', () => ({
  NotificationPreferencesSection: () => 'notification section',
}));

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <App>
        <MemoryRouter>
          <ProfilePage />
        </MemoryRouter>
      </App>
    </QueryClientProvider>,
  );
}

describe('ProfilePage', () => {
  beforeEach(() => {
    getCurrentUserMock.mockReset();
  });

  it('shows seven cards, the notifications last', async () => {
    getCurrentUserMock.mockResolvedValue({ auth_provider: 'LOCAL' });
    const { container } = renderPage();
    expect(await screen.findByText('notification section')).toBeInTheDocument();
    const titles = [...container.querySelectorAll('.ant-card-head-title')].map((n) => n.textContent);
    expect(titles).toHaveLength(7);
    expect(titles.slice(-2)).toEqual(['Slack account', 'Notifications']);
  });

  it('holds the notifications back until the profile is loaded', () => {
    getCurrentUserMock.mockReturnValue(new Promise(() => undefined));
    renderPage();
    expect(screen.getByText('Notifications')).toBeInTheDocument();
    expect(screen.queryByText('notification section')).not.toBeInTheDocument();
  });

  it.each(['SAML', 'OAUTH2', 'SCIM'])('offers no password form to a %s account', async (provider) => {
    getCurrentUserMock.mockResolvedValue({ auth_provider: provider });
    renderPage();
    expect(await screen.findByText('notification section')).toBeInTheDocument();
    expect(screen.queryByText('password form')).not.toBeInTheDocument();
    expect(screen.queryByText('two-factor section')).not.toBeInTheDocument();
  });

  it('shows why the profile could not be loaded', async () => {
    getCurrentUserMock.mockRejectedValue(networkError());
    renderPage();
    expect(await screen.findByText(/Could not reach the AccessFlow server/)).toBeInTheDocument();
  });
});
