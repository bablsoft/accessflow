import { AxiosError, type AxiosAdapter, type AxiosResponse } from 'axios';

/** Answers for the reads behind a list, used by the tests of its failed and empty states. */

type Request = Parameters<AxiosAdapter>[0];

/** What a read answers, by the end of its URL. */
export type Answers = Record<string, unknown>;

export const refusal = (config: Request, status: number, detail: string) =>
  Promise.reject(
    new AxiosError('failed', 'ERR_BAD_RESPONSE', config, undefined, {
      status,
      data: { detail },
      headers: {},
      config,
    } as AxiosResponse),
  );

/** Gives the answers, and refuses every other read. */
export const answering =
  (answers: Answers): AxiosAdapter =>
  (config) => {
    const end = Object.keys(answers).find((url) => config.url?.endsWith(url));
    return end === undefined
      ? refusal(config, 404, '')
      : Promise.resolve({
          status: 200,
          statusText: 'OK',
          headers: {},
          config,
          data: answers[end],
        });
  };

/** Fails the read at `url`. Every other read is answered, or refused in both cases. */
export const broken =
  (url: string, answers: Answers = {}): AxiosAdapter =>
  (config) =>
    config.url?.endsWith(url)
      ? refusal(config, 500, 'database is on fire')
      : answering(answers)(config);
