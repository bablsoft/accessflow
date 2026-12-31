import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { TFunction } from 'i18next';
import '@/i18n';
import { DOCS_BASE_URL } from '@/config/docs';
import { buildHelpMenuItems } from '../helpMenuItems';

const { availabilityMock } = vi.hoisted(() => ({ availabilityMock: vi.fn() }));

vi.mock('@/api/helpChat', async () => {
  const actual = await vi.importActual<typeof import('@/api/helpChat')>('@/api/helpChat');
  return { ...actual, fetchHelpChatAvailability: availabilityMock };
});

const { HelpMenu } = await import('../HelpMenu');
const { HelpChatLauncher } = await import('../HelpChatLauncher');
const { ShortcutProvider } = await import('@/shortcuts/ShortcutProvider');
const { ShortcutCheatSheet } = await import('@/shortcuts/ShortcutCheatSheet');
const { usePreferencesStore } = await import('@/store/preferencesStore');

function renderMenu(withLauncher = false) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <ShortcutProvider>
        <HelpMenu />
        <ShortcutCheatSheet />
        {withLauncher && <HelpChatLauncher />}
      </ShortcutProvider>
    </QueryClientProvider>,
  );
}

const button = () => screen.getByLabelText('Help and tours');

describe('HelpMenu', () => {
  beforeEach(() => {
    availabilityMock.mockReset();
    usePreferencesStore.setState({ helpChatOpen: false });
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('links to the documentation in a new tab, and leaves the assistant out while it is off', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    expect(screen.queryByText('Documentation')).toBeNull();
    fireEvent.click(button());

    const link = (await screen.findByText('Documentation')).closest('a');
    expect(link).toHaveAttribute('href', DOCS_BASE_URL);
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    await waitFor(() => expect(button()).toHaveAttribute('aria-expanded', 'true'));
    expect(screen.queryByText('Ask the help assistant')).toBeNull();
  });

  it('keeps working when the availability cannot be read', async () => {
    availabilityMock.mockRejectedValue(new Error('down'));
    renderMenu();
    fireEvent.click(button());
    expect(await screen.findByText('Documentation')).toBeInTheDocument();
    expect(screen.queryByText('Ask the help assistant')).toBeNull();
  });

  it('opens the assistant when the organization has it on', async () => {
    availabilityMock.mockResolvedValue({ enabled: true });
    renderMenu();
    fireEvent.click(button());
    fireEvent.click(await screen.findByText('Ask the help assistant'));
    expect(usePreferencesStore.getState().helpChatOpen).toBe(true);
  });

  it('shares one availability request with the launcher', async () => {
    availabilityMock.mockResolvedValue({ enabled: true });
    renderMenu(true);
    expect(await screen.findByLabelText('Ask the help assistant')).toBeInTheDocument();
    expect(availabilityMock).toHaveBeenCalledTimes(1);
  });

  it('opens the shortcut cheat sheet', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    fireEvent.click(await screen.findByText('Keyboard shortcuts'));
    expect(await screen.findByText('Show this list')).toBeInTheDocument();
  });

  it('keeps the Enter that chose an entry from pressing what takes the focus next', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    const item = (await screen.findByText('Keyboard shortcuts')).closest('li')!;
    // `fireEvent` returns false when the default action was prevented.
    expect(fireEvent.keyDown(item, { key: 'Enter', keyCode: 13, which: 13 })).toBe(false);
    expect(await screen.findByText('Show this list')).toBeInTheDocument();
  });

  it('closes for the `?` it shows, and opens the cheat sheet', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    const item = (await screen.findByText('Documentation')).closest('li')!;
    fireEvent.keyDown(item, { key: 'a', keyCode: 65 });
    expect(button()).toHaveAttribute('aria-expanded', 'true');

    item.focus();
    fireEvent.keyDown(item, { key: '?', keyCode: 191, shiftKey: true });
    expect(await screen.findByText('Show this list')).toBeInTheDocument();
    expect(button()).toHaveAttribute('aria-expanded', 'false');
  });

  it('gives the focus back to its button when it closes', async () => {
    availabilityMock.mockResolvedValue({ enabled: false });
    renderMenu();
    fireEvent.click(button());
    const item = (await screen.findByText('Documentation')).closest('li')!;
    item.focus();
    expect(item).toHaveFocus();
    fireEvent.keyDown(item, { key: 'Escape', keyCode: 27, which: 27 });
    expect(button()).toHaveFocus();
  });
});

describe('buildHelpMenuItems', () => {
  const t = ((key: string) => key) as unknown as TFunction;
  const build = (assistantEnabled: boolean) =>
    buildHelpMenuItems({ t, assistantEnabled, openShortcuts: vi.fn(), openAssistant: vi.fn() });

  it('lists the entries in order', () => {
    expect(build(false).map((item) => item?.key)).toEqual(['documentation', 'shortcuts']);
    expect(build(true).map((item) => item?.key)).toEqual(['documentation', 'shortcuts', 'assistant']);
  });

  it('opens the documentation unless the link itself was clicked', () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null);
    const [documentation] = build(false);
    const item = document.createElement('li');
    const link = item.appendChild(document.createElement('a'));
    const press = (type: string, target: Element) =>
      (documentation as { onClick: (info: unknown) => void }).onClick({ domEvent: { type, target } });

    press('click', link);
    expect(open).not.toHaveBeenCalled();
    press('keydown', item);
    expect(open).toHaveBeenCalledExactlyOnceWith(DOCS_BASE_URL, '_blank', 'noopener,noreferrer');
    press('click', item);
    expect(open).toHaveBeenCalledTimes(2);
    open.mockRestore();
  });
});
