import { describe, expect, it } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import { clientSide, enumParam, pageParam, textParam } from '@/utils/listUrlParams';
import { useListUrlState } from '../useListUrlState';

const SPEC = {
  status: enumParam(['OPEN', 'CLOSED'] as const),
  name: textParam(),
  q: clientSide(textParam()),
  page: pageParam(),
};

function setup(initial: string) {
  const wrapper = ({ children }: { children: ReactNode }) => (
    <MemoryRouter initialEntries={['/before', initial]} initialIndex={1}>
      {children}
    </MemoryRouter>
  );
  return renderHook(
    () => ({ list: useListUrlState(SPEC), location: useLocation(), navigate: useNavigate() }),
    { wrapper },
  );
}

describe('useListUrlState', () => {
  it('reads the URL and ignores a malformed value', () => {
    const { result } = setup('/x?status=OPEN&page=nope');
    expect(result.current.list.values).toEqual({ status: 'OPEN', name: '', q: '', page: 0 });
  });

  it('writes a change, returns to the first page and keeps foreign parameters', () => {
    const { result } = setup('/x?tab=queries&page=3');
    act(() => result.current.list.set({ status: 'CLOSED' }));
    expect(result.current.location.search).toBe('?tab=queries&status=CLOSED');
    expect(result.current.list.values.page).toBe(0);
  });

  it('replaces the history entry instead of adding one', () => {
    const { result } = setup('/x');
    act(() => result.current.list.set({ status: 'OPEN' }));
    act(() => result.current.navigate(-1));
    expect(result.current.location.pathname).toBe('/before');
  });

  it('keeps both of two changes made before the next render', () => {
    const { result } = setup('/x');
    act(() => {
      result.current.list.set({ status: 'OPEN' });
      result.current.list.set({ name: 'etl' });
    });
    expect(result.current.location.search).toBe('?status=OPEN&name=etl');
  });

  it('builds on a URL that changed elsewhere', () => {
    const { result } = setup('/x?status=OPEN');
    act(() => void result.current.navigate('/x?name=etl'));
    act(() => result.current.list.set({ page: 2 }));
    expect(result.current.location.search).toBe('?name=etl&page=2');
  });

  it('reset drops its own parameters only', () => {
    const { result } = setup('/x?tab=queries&status=OPEN&q=a&page=3');
    act(() => result.current.list.reset());
    expect(result.current.location.search).toBe('?tab=queries');
  });

  describe('freshEntry (#1507)', () => {
    it('names the entry of a visit without parameters of the list', () => {
      const { result } = setup('/x?tab=queries');
      expect(result.current.list.freshEntry).toBe(result.current.location.key);
    });

    it('is null when the URL names a parameter, even with a malformed value', () => {
      expect(setup('/x?status=nope').result.current.list.freshEntry).toBeNull();
    });

    it('stays null for an entry the list has cleared, also after coming back to it', () => {
      const { result } = setup('/x?status=OPEN');
      act(() => result.current.list.reset());
      expect(result.current.location.search).toBe('');
      expect(result.current.list.freshEntry).toBeNull();

      act(() => void result.current.navigate('/other'));
      expect(result.current.list.freshEntry).not.toBeNull();
      act(() => void result.current.navigate(-1));
      expect(result.current.list.freshEntry).toBeNull();
    });

    it('keeps the state another part of the app put on the entry', () => {
      const { result } = setup('/x');
      act(() => void result.current.navigate('/x', { state: { from: 'here' } }));
      act(() => result.current.list.set({ status: 'OPEN' }));
      expect(result.current.location.state).toMatchObject({ from: 'here' });
    });
  });
});
