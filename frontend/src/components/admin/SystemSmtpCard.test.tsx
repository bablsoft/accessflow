import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';

const getSystemSmtp = vi.fn();
const updateSystemSmtp = vi.fn();

vi.mock('@/api/admin', async (importOriginal) => {
  const original = await importOriginal<typeof import('@/api/admin')>();
  return {
    ...original,
    getSystemSmtp: (...args: unknown[]) => getSystemSmtp(...args),
    updateSystemSmtp: (...args: unknown[]) => updateSystemSmtp(...args),
  };
});

const { SystemSmtpCard } = await import('./SystemSmtpCard');

const config = {
  host: 'smtp.example.com',
  port: 587,
  username: 'mailer',
  smtp_password: '********',
  tls: true,
  from_address: 'no-reply@example.com',
  from_name: 'AccessFlow',
};

function renderCard() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <App>
        <SystemSmtpCard />
      </App>
    </QueryClientProvider>,
  );
}

describe('SystemSmtpCard', () => {
  beforeEach(() => {
    getSystemSmtp.mockReset();
    getSystemSmtp.mockResolvedValue(config);
    updateSystemSmtp.mockReset();
  });

  it('leaves the masked password out of a save, so the stored one is kept', async () => {
    updateSystemSmtp.mockResolvedValue(config);
    renderCard();

    fireEvent.click(await screen.findByRole('button', { name: /Edit/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));

    await waitFor(() => expect(updateSystemSmtp).toHaveBeenCalled());
    const body = updateSystemSmtp.mock.calls[0]![0] as Record<string, unknown>;
    expect(body.host).toBe('smtp.example.com');
    expect(body).not.toHaveProperty('smtp_password');
  });

  it('puts the "enter the password again" refusal on the password box', async () => {
    updateSystemSmtp.mockRejectedValue(
      Object.assign(new Error('failed'), {
        isAxiosError: true,
        response: {
          status: 422,
          data: {
            error: 'SYSTEM_SMTP_SECRET_REQUIRED',
            title: 'Unprocessable Content',
            detail: 'Enter the password again.',
          },
        },
      }),
    );
    renderCard();

    fireEvent.click(await screen.findByRole('button', { name: /Edit/ }));
    fireEvent.change(await screen.findByLabelText('Host'), {
      target: { value: 'smtp.elsewhere.com' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    const password = screen.getByLabelText('Password').closest('.ant-form-item') as HTMLElement;
    await waitFor(() => expect(password).toHaveTextContent('Enter the password again.'));
    // The dialog stays open so the password can be typed in.
    expect(screen.getByLabelText('Host')).toHaveValue('smtp.elsewhere.com');
  });
});
