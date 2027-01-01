import type { ComponentProps } from 'react';
import { describe, expect, it, beforeEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Routes, Route, useLocation } from 'react-router-dom';
import '@/i18n';
import { AuthGuard } from '../AuthGuard';
import { useAuthStore } from '@/store/authStore';
import type { AuthUser } from '@/api/auth';

function setUser(partial: Partial<AuthUser> | null) {
  if (partial === null) {
    useAuthStore.setState({ user: null, accessToken: null });
    return;
  }
  useAuthStore.setState({
    user: {
      id: 'u-1',
      email: 'a@b.c',
      display_name: 'A',
      role: 'ADMIN',
      role_id: null,
      permissions: [],
      auth_provider: 'LOCAL',
      totp_enabled: false,
      platform_admin: false,
      preferred_language: null,
      ...partial,
    },
    accessToken: 'token',
  });
}

function Location() {
  return <output data-testid="location">{useLocation().pathname}</output>;
}

function renderGuard(guard: Omit<ComponentProps<typeof AuthGuard>, 'children'>) {
  return render(
    <MemoryRouter initialEntries={['/secret']}>
      <Location />
      <Routes>
        <Route
          path="/secret"
          element={
            <AuthGuard {...guard}>
              <div>secret content</div>
            </AuthGuard>
          }
        />
        <Route path="/dashboard" element={<div>dashboard page</div>} />
        <Route path="/login" element={<div>login page</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

function expectNoAccess() {
  expect(
    screen.getByRole('heading', { level: 1, name: "You don't have access to this page" }),
  ).toBeInTheDocument();
  expect(screen.getByTestId('location')).toHaveTextContent('/secret');
  expect(screen.queryByText('secret content')).toBeNull();
}

describe('AuthGuard requirePermission', () => {
  it('renders children for a holder of any one of the permissions', () => {
    setUser({ permissions: ['QUERY_REVIEW'] });
    renderGuard({ requirePermission: ['USER_MANAGE', 'QUERY_REVIEW'] });
    expect(screen.getByText('secret content')).toBeInTheDocument();
  });

  it('shows anyone else the no-access screen, without naming the permission', () => {
    setUser({ permissions: ['QUERY_SUBMIT_SELECT'] });
    const { container } = renderGuard({ requirePermission: 'USER_MANAGE' });
    expectNoAccess();
    expect(container).not.toHaveTextContent(/USER_MANAGE|permission/i);
  });

  it('redirects an unauthenticated user to /login', () => {
    setUser(null);
    renderGuard({ requirePermission: 'USER_MANAGE' });
    expect(screen.getByText('login page')).toBeInTheDocument();
  });
});

describe('AuthGuard requirePlatformAdmin', () => {
  beforeEach(() => setUser(null));

  it('renders children for a platform admin', () => {
    setUser({ platform_admin: true });
    renderGuard({ requirePlatformAdmin: true });
    expect(screen.getByText('secret content')).toBeInTheDocument();
  });

  it('shows a non-platform-admin the no-access screen and keeps the URL', () => {
    setUser({ platform_admin: false });
    renderGuard({ requirePlatformAdmin: true });
    expectNoAccess();
  });

  it('redirects an unauthenticated user to /login', () => {
    setUser(null);
    renderGuard({ requirePlatformAdmin: true });
    expect(screen.getByText('login page')).toBeInTheDocument();
  });
});

describe('AuthGuard and the self-service surface flags', () => {
  beforeEach(() => setUser(null));

  // The flags only stop offering the entries; the guard must keep honouring the permission alone,
  // so a notification or bookmark deep link into a switched-off surface still opens.
  it('still renders a permitted page when the organization offers neither surface', () => {
    setUser({
      permissions: ['ACCESS_REQUEST_REVIEW'],
      offers_access_requests: false,
      offers_erasure_requests: false,
    });
    render(
      <MemoryRouter initialEntries={['/admin/access-requests']}>
        <Routes>
          <Route
            path="/admin/access-requests"
            element={
              <AuthGuard requirePermission="ACCESS_REQUEST_REVIEW">
                <div>access request queue</div>
              </AuthGuard>
            }
          />
          <Route path="/dashboard" element={<div>dashboard page</div>} />
        </Routes>
      </MemoryRouter>,
    );
    expect(screen.getByText('access request queue')).toBeInTheDocument();
  });
});
