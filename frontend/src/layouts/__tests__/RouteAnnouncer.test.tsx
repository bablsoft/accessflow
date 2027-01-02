import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { useRef } from 'react';
import { Link, MemoryRouter, Navigate, Route, Routes } from 'react-router-dom';
import { useDocumentTitle } from '@/hooks/useDocumentTitle';
import { RouteAnnouncer } from '../RouteAnnouncer';

function Page({ title, field = false }: { title: string; field?: boolean }) {
  useDocumentTitle(title);
  return field ? <input aria-label="field" autoFocus /> : <h1>{title}</h1>;
}

const TARGETS = ['/users', '/old', '/queries?tab=api', '/form', '/queries/1', '/queries/2'];

function Shell() {
  const main = useRef<HTMLElement>(null);
  return (
    <>
      <button type="button">menu</button>
      {TARGETS.map((to) => <Link key={to} to={to}>{to}</Link>)}
      <main ref={main} tabIndex={-1}>
        <Routes>
          <Route path="/queries" element={<Page title="Query history" />} />
          <Route path="/queries/:id" element={<Page title="Query" />} />
          <Route path="/users" element={<Page title="Users" />} />
          <Route path="/form" element={<Page title="Form" field />} />
          <Route path="/old" element={<Navigate to="/users" replace />} />
        </Routes>
      </main>
      <RouteAnnouncer target={main} />
    </>
  );
}

const open = (path: string) => {
  render(<MemoryRouter initialEntries={[path]}><Shell /></MemoryRouter>);
  screen.getByRole('button', { name: 'menu' }).focus();
};
/** `fireEvent` leaves the focus where it is, as a shortcut or the palette does. */
const visit = (to: string) => fireEvent.click(screen.getByRole('link', { name: to }));
const said = () => screen.getByTestId('route-announcer').textContent;
const main = () => screen.getByRole('main');

describe('RouteAnnouncer', () => {
  it.each(['/queries', '/old'])('leaves the first page, %s, to the browser', (path) => {
    open(path);
    expect(said()).toBe('');
    expect(main()).not.toHaveFocus();
  });

  it('moves the focus into the page and reads its title after a navigation', () => {
    open('/queries');
    expect(screen.getByTestId('route-announcer')).toHaveAttribute('aria-live', 'polite');
    visit('/users');
    expect(main()).toHaveFocus();
    expect(said()).toBe('Users');
  });

  it('follows a redirect to the page it leads to', () => {
    open('/queries');
    visit('/old');
    expect(main()).toHaveFocus();
    expect(said()).toBe('Users');
  });

  it('does nothing when only the query string changes', () => {
    open('/queries');
    visit('/queries?tab=api');
    expect(screen.getByRole('button', { name: 'menu' })).toHaveFocus();
    expect(said()).toBe('');
  });

  it('keeps the focus on a field the new page focused itself', () => {
    open('/queries');
    visit('/form');
    expect(screen.getByLabelText('field')).toHaveFocus();
    expect(said()).toBe('Form');
  });

  it('reads the title again when the next page has the same one', () => {
    open('/queries');
    visit('/queries/1');
    const first = screen.getByTestId('route-announcer').firstChild;
    visit('/queries/2');
    expect(said()).toBe('Query');
    expect(screen.getByTestId('route-announcer').firstChild).not.toBe(first);
  });
});
