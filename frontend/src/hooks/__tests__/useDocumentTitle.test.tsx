import { describe, expect, it } from 'vitest';
import { render, renderHook, screen } from '@testing-library/react';
import { currentPageTitle, useCurrentPageTitle, useDocumentTitle } from '../useDocumentTitle';

function Page({ title, children }: { title: string; children?: React.ReactNode }) {
  useDocumentTitle(title);
  return children;
}

const Current = () => <output>{useCurrentPageTitle() ?? 'none'}</output>;

describe('useDocumentTitle', () => {
  it('names the tab while mounted, follows a new title, and leaves the app name behind', () => {
    const { rerender, unmount } = renderHook(({ title }) => useDocumentTitle(title), {
      initialProps: { title: 'Users' },
    });
    expect(document.title).toBe('Users · AccessFlow');
    rerender({ title: 'Groups' });
    expect(document.title).toBe('Groups · AccessFlow');
    unmount();
    expect(document.title).toBe('AccessFlow');
  });

  it('lets the last one mounted win, and gives the title back to the one below it', () => {
    const tree = (inner: boolean, outer = 'Editor') => (
      <>
        <Page key="outer" title={outer} />
        {inner && <Page key="inner" title="Draft" />}
      </>
    );
    const { rerender } = render(tree(false));
    rerender(tree(true));
    expect(document.title).toBe('Draft · AccessFlow');
    // A change below does not take the tab over.
    rerender(tree(true, 'Editor 2'));
    expect(document.title).toBe('Draft · AccessFlow');
    rerender(tree(false, 'Editor 2'));
    expect(document.title).toBe('Editor 2 · AccessFlow');
  });

  it('treats a blank title as none', () => {
    const { rerender } = render(<Page title=" " />);
    expect(document.title).toBe('AccessFlow');
    expect(currentPageTitle()).toBeNull();
    rerender(<Page title="Loaded" />);
    expect(currentPageTitle()).toBe('Loaded');
    rerender(<Page title="" />);
    expect(currentPageTitle()).toBeNull();
  });

  it('tells its readers about a new title', () => {
    const { rerender } = render(<><Current /><Page title="Users" /></>);
    expect(screen.getByRole('status')).toHaveTextContent('Users');
    rerender(<><Current /><Page title="Groups" /></>);
    expect(screen.getByRole('status')).toHaveTextContent('Groups');
  });
});
