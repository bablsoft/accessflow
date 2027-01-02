import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import type { ReactNode } from 'react';
import '@/i18n';
import type { AuthUser } from '@/api/auth';
import { CommandPaletteContext } from '@/components/command/CommandPaletteContext';
import { useAuthStore } from '@/store/authStore';
import { ForbiddenPage, NotFoundPage, ResourceNotFound } from '../RouteStatus';

function Location() {
  return <span data-testid="location">{useLocation().pathname}</span>;
}

function renderAt(element: ReactNode, openPalette = vi.fn()) {
  render(
    <CommandPaletteContext value={openPalette}>
      <MemoryRouter initialEntries={['/before', '/here']}>
        <Location />
        <Routes>
          <Route path="/here" element={element} />
          <Route path="*" element={null} />
        </Routes>
      </MemoryRouter>
    </CommandPaletteContext>,
  );
  return openPalette;
}

const at = () => screen.getByTestId('location').textContent;
const button = (name: string) => screen.getByRole('button', { name });
const signIn = (permissions: string[]) =>
  useAuthStore.setState({ user: { id: 'u', permissions } as unknown as AuthUser });

describe('RouteStatus', () => {
  beforeEach(() => signIn(['QUERY_SUBMIT_SELECT']));
  afterEach(() => {
    vi.restoreAllMocks();
    useAuthStore.setState({ user: null });
  });

  it('says that a page does not exist, and opens the search', () => {
    const openPalette = renderAt(<NotFoundPage />);
    expect(screen.getByRole('status')).toContainElement(
      screen.getByRole('heading', { level: 1, name: 'Page not found' }),
    );
    expect(document.title).toBe('Page not found · AccessFlow');
    fireEvent.click(button('Open search'));
    expect(openPalette).toHaveBeenCalledTimes(1);
    expect(at()).toBe('/here');
  });

  it.each([
    ['the dashboard', ['QUERY_SUBMIT_SELECT'], '/dashboard'],
    ['the auditor page for an auditor', ['COMPLIANCE_REPORT_VIEW'], '/admin/auditor'],
  ])('goes home to %s', (_name, permissions, home) => {
    signIn(permissions);
    renderAt(<NotFoundPage />);
    fireEvent.click(button('Go to home'));
    expect(at()).toBe(home);
  });

  it('says that the role does not include a page, and goes back', () => {
    vi.spyOn(window.history, 'length', 'get').mockReturnValue(2);
    renderAt(<ForbiddenPage />);
    expect(screen.getByRole('status')).toContainElement(
      screen.getByRole('heading', { level: 1, name: "You don't have access to this page" }),
    );
    expect(document.title).toBe("You don't have access to this page · AccessFlow");
    expect(button('Go to home')).toBeInTheDocument();
    fireEvent.click(button('Go back'));
    expect(at()).toBe('/before');
  });

  it('does not offer to go back when there is nothing behind the page', () => {
    vi.spyOn(window.history, 'length', 'get').mockReturnValue(1);
    renderAt(<ForbiddenPage />);
    expect(button('Go to home')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Go back' })).toBeNull();
  });

  it('has one answer for a missing and a hidden item, and leads to the list', () => {
    renderAt(<ResourceNotFound backTo="/queries" />);
    expect(screen.getByRole('heading', { level: 2, name: 'Not found' })).toBeInTheDocument();
    expect(
      screen.getByText('This item does not exist, or you do not have access to it.'),
    ).toBeInTheDocument();
    fireEvent.click(button('Back to list'));
    expect(at()).toBe('/queries');
  });
});
