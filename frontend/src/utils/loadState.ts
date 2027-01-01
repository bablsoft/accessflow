import { isAxiosError } from 'axios';

/**
 * Whether the server answered 404: the item is missing, or the caller may not see it. No other
 * status may be worded as "not found".
 */
export function isNotFoundError(err: unknown): boolean {
  return isAxiosError(err) && err.response?.status === 404;
}
