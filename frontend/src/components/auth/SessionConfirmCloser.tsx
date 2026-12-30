import { useEffect } from 'react';
import { Modal } from 'antd';
import { useAuthStore } from '@/store/authStore';

/**
 * Closes every open `modal.confirm` when the signed-in user goes away or changes. Confirms render
 * in `<AntdApp>`, above the signed-in tree, so they outlive the page that opened them, and OK would
 * still run the previous user's action. Toasts live there too and are left alone: "Session expired"
 * has to survive the redirect to `/login`.
 */
export function SessionConfirmCloser(): null {
  const userId = useAuthStore((s) => s.user?.id);
  useEffect(() => () => Modal.destroyAll(), [userId]);
  return null;
}
