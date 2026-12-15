import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import '@/i18n';
import { CredentialsStaleTag } from './CredentialsStaleTag';

describe('CredentialsStaleTag', () => {
  it('renders nothing while the credentials are fresh', () => {
    const { container } = render(
      <CredentialsStaleTag connector={{ credentials_stale: false, credentials_rotated_at: null }} />,
    );
    expect(container).toBeEmptyDOMElement();
  });

  it('names the age in its label when stale', () => {
    const rotatedAt = new Date(Date.now() - 100 * 86_400_000).toISOString();
    render(<CredentialsStaleTag connector={{ credentials_stale: true, credentials_rotated_at: rotatedAt }} />);
    const tag = screen.getByText('Stale');
    expect(tag.closest('[aria-label]')?.getAttribute('aria-label')).toMatch(/\(100 days ago\)/);
    fireEvent.mouseEnter(tag);
  });

  it('falls back to a generic label without a rotation date', () => {
    render(<CredentialsStaleTag connector={{ credentials_stale: true }} />);
    expect(screen.getByText('Stale').closest('[aria-label]')?.getAttribute('aria-label')).toBe(
      'These credentials are older than the configured maximum age.',
    );
  });
});
