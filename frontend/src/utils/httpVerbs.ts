/** The HTTP verbs offered wherever a verb is picked. Routing policies accept other verbs too. */
export const HTTP_VERBS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS', 'TRACE'] as const;

export type HttpVerb = (typeof HTTP_VERBS)[number];
