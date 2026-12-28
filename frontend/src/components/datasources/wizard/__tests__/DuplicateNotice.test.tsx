import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import '@/i18n';
import type { Datasource } from '@/types/api';
import { DuplicateNotice } from '../DuplicateNotice';

describe('DuplicateNotice', () => {
  it('names the source, links to it and lists what is not copied', () => {
    render(<DuplicateNotice source={{ id: 'ds-1', name: 'Prod' } as Datasource} />);
    const notice = screen.getByRole('alert');
    expect(notice).toHaveTextContent('Copy of Prod');
    for (const part of [
      'passwords and keys',
      'read replicas',
      'access grants',
      'reviewers',
      'masking',
      'row security',
      'classification tags',
      'discovery settings',
      'export policies',
      'row limits',
      'data budgets',
      'routing policy',
      'decision hook',
      'retention policy',
    ]) {
      expect(notice).toHaveTextContent(part);
    }
    expect(screen.getByRole('link', { name: 'Open the original’s settings' })).toHaveAttribute(
      'href',
      '/datasources/ds-1/settings',
    );
  });
});
