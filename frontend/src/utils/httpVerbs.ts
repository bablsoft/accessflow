/** The HTTP verbs a governed API call can carry — mirrors the backend's routing-policy allow-list. */
export const HTTP_VERBS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS', 'TRACE'] as const;

export type HttpVerb = (typeof HTTP_VERBS)[number];
