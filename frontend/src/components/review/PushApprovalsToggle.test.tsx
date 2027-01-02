import { fireEvent, render, screen } from '@testing-library/react';
import { App } from 'antd';
import { expect, it, vi } from 'vitest';
import { problemError } from '@/mocks/problemError';
import '@/i18n';

const subscription = {
  supported: true,
  permission: 'default',
  enabled: false,
  busy: false,
  enable: vi.fn(),
  disable: vi.fn(),
};
vi.mock('@/hooks/usePushSubscription', () => ({ usePushSubscription: () => subscription }));

const { PushApprovalsToggle } = await import('./PushApprovalsToggle');

it.each([
  [true, 1],
  [false, 0],
])('is a step of the review tour only where the browser has push: %s (#1472)', (supported, count) => {
  subscription.supported = supported;
  const { container } = render(<App><PushApprovalsToggle /></App>);
  expect(container.querySelectorAll('button[data-tour="reviews-push"]')).toHaveLength(count);
});

it.each([
  ['the reason of the server', problemError('Push is not configured', 503), 'Push is not configured'],
  ['its own text when the browser refuses', new DOMException('aborted'), "Couldn't update push approvals"],
])('says why push could not be enabled: %s (#1512)', async (_case, error, text) => {
  subscription.supported = true;
  subscription.enable.mockRejectedValueOnce(error);
  render(<App><PushApprovalsToggle /></App>);
  fireEvent.click(screen.getByRole('button'));
  expect(await screen.findByText(new RegExp(text))).toBeInTheDocument();
});
