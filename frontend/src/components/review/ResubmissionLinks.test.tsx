import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import '@/i18n';
import { ResubmissionLinks } from './ResubmissionLinks';

const setup = (request: Parameters<typeof ResubmissionLinks>[0]['request']) =>
  render(
    <MemoryRouter>
      <ResubmissionLinks request={request} pathFor={(id) => `/queries/${id}`} />
    </MemoryRouter>,
  );

describe('ResubmissionLinks (#1458)', () => {
  it('links to the request this one replaces and to the one that replaces it', () => {
    setup({
      resubmission_of: { id: '11111111-aaaa', status: 'REJECTED' },
      resubmitted_as_id: '22222222-bbbb',
    });
    expect(screen.getByTestId('resubmission-link-of')).toHaveTextContent(
      'Resubmission of 11111111',
    );
    expect(screen.getByText('11111111')).toHaveAttribute('href', '/queries/11111111-aaaa');
    expect(screen.getByTestId('resubmission-link-as')).toHaveTextContent('Resubmitted as 22222222');
    expect(screen.getByText('22222222')).toHaveAttribute('href', '/queries/22222222-bbbb');
  });

  it('renders nothing for a request that is neither', () => {
    const { container } = setup({ resubmission_of: null });
    expect(container).toBeEmptyDOMElement();
  });
});
