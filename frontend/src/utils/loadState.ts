import { isAxiosError } from 'axios';

/**
 * Whether the server answered 404. It gives a missing item and one the caller may not see the same
 * 404, so this is the only status the interface may word as "not found".
 */
export function isNotFoundError(err: unknown): boolean {
  return isAxiosError(err) && err.response?.status === 404;
}
