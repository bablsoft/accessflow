import { AxiosError, type AxiosResponse } from 'axios';

/** A failed request as the API client reports it: the server answered with this `detail`. */
export function problemError(
  detail: string,
  status = 400,
  body: Record<string, unknown> = {},
): AxiosError {
  const response = { status, data: { detail, ...body }, headers: {}, config: {} } as AxiosResponse;
  return new AxiosError('Request failed', undefined, undefined, undefined, response);
}

/** A request that got no answer. */
export function networkError(): AxiosError {
  return new AxiosError('Network Error', 'ERR_NETWORK');
}
