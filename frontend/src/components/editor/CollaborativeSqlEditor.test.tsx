import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import '@/i18n';
import type { QueryCollabProvider } from '@/realtime/collabProvider';
import { CollaborativeSqlEditor } from './CollaborativeSqlEditor';

const provider = { extension: () => [], text: '' } as unknown as QueryCollabProvider;

describe('CollaborativeSqlEditor', () => {
  it('has a name, shows how to leave it, and is renamed in place', () => {
    const { rerender } = render(<CollaborativeSqlEditor ariaLabel="SQL query" provider={provider} />);
    const editor = screen.getByRole('textbox', { name: 'SQL query' });
    const hint = screen.getByText('Tab indents. Press Esc, then Tab, to leave the editor.');
    expect(hint).not.toHaveClass('u-sr-only');
    expect(editor).toHaveAttribute('aria-describedby', hint.id);

    rerender(<CollaborativeSqlEditor ariaLabel="SQL-Abfrage" provider={provider} />);
    expect(screen.getByRole('textbox', { name: 'SQL-Abfrage' })).toBe(editor);
  });
});
