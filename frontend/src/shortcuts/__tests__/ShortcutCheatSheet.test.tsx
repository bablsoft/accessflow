import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { ConfigProvider } from 'antd';
import type { ReactNode } from 'react';
import '@/i18n';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { ShortcutId } from '../definitions';
import { ShortcutCheatSheet } from '../ShortcutCheatSheet';
import { ShortcutProvider } from '../ShortcutProvider';
import { useShortcut } from '../useShortcut';

function Use({ id }: { id: ShortcutId }) {
  useShortcut(id, vi.fn());
  return null;
}

const show = (children?: ReactNode) =>
  render(
    <ConfigProvider theme={{ token: { motion: false } }}>
      <ShortcutProvider>
        {children}
        <ShortcutCheatSheet />
      </ShortcutProvider>
    </ConfigProvider>,
  );

const rowOf = (label: string) => screen.getByText(label).closest('div') as HTMLElement;

describe('ShortcutCheatSheet', () => {
  afterEach(() => usePreferencesStore.setState({ characterShortcuts: true }));

  it('opens on ? and closes on Escape', async () => {
    show();
    expect(screen.queryByText('Keyboard shortcuts')).toBeNull();
    fireEvent.keyDown(window, { key: '?', shiftKey: true });
    expect(await screen.findByText('Keyboard shortcuts')).toBeInTheDocument();
    expect(rowOf('Show this list')).toHaveTextContent('?');
    fireEvent.keyDown(window, { key: 'Escape', code: 'Escape', keyCode: 27 });
    await waitFor(() => expect(screen.queryByText('Keyboard shortcuts')).toBeNull());
  });

  it('lists only the shortcuts that work, and a page group only on its page', async () => {
    show(<><Use id="nav.queries" /><Use id="review.next" /></>);
    fireEvent.keyDown(window, { key: '?' });
    await screen.findByText('Keyboard shortcuts');
    expect(rowOf('Go to the query history')).toHaveTextContent('GthenQ');
    expect(rowOf('Next request')).toHaveTextContent('Jor↓');
    expect(screen.getByText('On this page')).toBeInTheDocument();
    expect(screen.getByText('Review queue', { selector: 'h2' })).toHaveTextContent(/^Review queue$/);
    expect(screen.queryByText('Go to datasources')).toBeNull();
    expect(screen.queryByText('Approve')).toBeNull();
    expect(screen.queryByText('Query editor')).toBeNull();
  });

  it('turns the single-key shortcuts off, and then lists only the keys that still work', async () => {
    show(<><Use id="nav.queries" /><Use id="review.next" /><Use id="review.approve" /><Use id="palette.open" /></>);
    fireEvent.keyDown(window, { key: '?' });
    const toggle = await screen.findByRole('switch', { name: 'Single-key shortcuts' });
    expect(toggle).toBeChecked();
    expect(toggle).toHaveAccessibleDescription(/speech input/);

    fireEvent.click(toggle);
    expect(toggle).not.toBeChecked();
    expect(usePreferencesStore.getState().characterShortcuts).toBe(false);
    expect(rowOf('Next request')).toHaveTextContent(/↓$/);
    expect(rowOf('Next request')).not.toHaveTextContent('or');
    expect(screen.getByText('Open or close search')).toBeInTheDocument();
    for (const gone of ['Approve', 'Show this list', 'Go to the query history']) {
      expect(screen.queryByText(gone)).toBeNull();
    }
  });
});
