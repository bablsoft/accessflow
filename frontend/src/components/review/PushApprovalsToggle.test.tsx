import { render } from '@testing-library/react';
import { App } from 'antd';
import { expect, it, vi } from 'vitest';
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
