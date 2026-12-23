import type { ApiCallTemplateContent } from '@/types/api';

/** Renders file content the diff cannot show usefully, e.g. "file content, 12 KB (#1a2b3c4d)". */
export type DescribeFile = (bytes: number, fingerprint: string) => string;

/** A short content hash (FNV-1a), so two different files of one size still differ in the diff. */
function fingerprint(text: string): string {
  let hash = 0x811c9dc5;
  for (let i = 0; i < text.length; i += 1) {
    hash = Math.imul(hash ^ text.charCodeAt(i), 0x01000193);
  }
  return (hash >>> 0).toString(16).padStart(8, '0');
}

function base64Bytes(base64: string): number {
  const padding = base64.endsWith('==') ? 2 : base64.endsWith('=') ? 1 : 0;
  return Math.max(0, Math.floor((base64.length * 3) / 4) - padding);
}

/** The backend stores these as `jsonb`, which reorders keys, so they are sorted for the diff. */
function sorted(record: Record<string, string> | null | undefined): Record<string, string> {
  return Object.fromEntries(
    Object.entries(record ?? {}).sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0)),
  );
}

/**
 * A template version as stable text for the version diff: the settings as JSON, then a raw body
 * exactly as it was typed. Uploaded files are replaced by a size note.
 */
export function apiCallTemplateText(
  content: ApiCallTemplateContent,
  describeFile: DescribeFile,
): string {
  // A template written through the API may have a file field without content.
  const file = (base64 = '') => describeFile(base64Bytes(base64), fingerprint(base64));
  const body = content.request_body ?? '';
  const isBinary = content.body_type === 'BINARY';
  const settings = {
    name: content.name,
    description: content.description ?? null,
    tags: content.tags,
    visibility: content.visibility,
    connector_id: content.connector_id ?? null,
    operation_id: content.operation_id ?? null,
    verb: content.verb,
    request_path: content.request_path,
    query_params: sorted(content.query_params),
    request_headers: sorted(content.request_headers),
    body_type: content.body_type ?? null,
    request_content_type: content.request_content_type ?? null,
    form_fields: (content.form_fields ?? []).map((field) => ({
      key: field.key,
      type: field.type,
      value: field.type === 'FILE' ? file(field.value) : field.value,
      filename: field.filename ?? null,
      content_type: field.content_type ?? null,
    })),
    binary_filename: content.binary_filename ?? null,
    ...(isBinary && body ? { request_body: file(body) } : {}),
  };
  const text = JSON.stringify(settings, null, 2);
  return isBinary || !body ? text : `${text}\n\n${body}`;
}
