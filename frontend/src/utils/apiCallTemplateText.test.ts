import { describe, expect, it } from 'vitest';
import { apiCallTemplateText } from './apiCallTemplateText';
import type { ApiCallTemplateContent } from '@/types/api';

const describeFile = (bytes: number, fingerprint: string) => `file ${bytes} #${fingerprint}`;
const content: ApiCallTemplateContent = {
  name: 'Create user',
  tags: ['ops'],
  visibility: 'PRIVATE',
  verb: 'POST',
  request_path: '/users',
};
const text = (overrides: Partial<ApiCallTemplateContent> = {}) =>
  apiCallTemplateText({ ...content, ...overrides }, describeFile);

describe('apiCallTemplateText', () => {
  it('prints the settings as JSON with absent fields as null', () => {
    const parsed = JSON.parse(text()) as Record<string, unknown>;
    expect(parsed).toMatchObject({ name: 'Create user', verb: 'POST', connector_id: null });
    expect(parsed.request_headers).toEqual({});
  });

  it('is stable when the server returns header keys in another order', () => {
    expect(text({ request_headers: { b: '2', a: '1' } })).toBe(
      text({ request_headers: { a: '1', b: '2' } }),
    );
  });

  it('appends a raw body exactly as typed', () => {
    const body = '{\n  "id": 12345678901234567890\n}';
    expect(text({ body_type: 'RAW', request_body: body }).endsWith(`\n\n${body}`)).toBe(true);
  });

  it('replaces a binary body with a size note that still tells two files apart', () => {
    const one = text({ body_type: 'BINARY', request_body: 'QUJD', binary_filename: 'a.bin' });
    const two = text({ body_type: 'BINARY', request_body: 'QUJE', binary_filename: 'a.bin' });
    expect(one).toContain('file 3 #');
    expect(one).not.toContain('QUJD');
    expect(one).not.toBe(two);
  });

  it('counts padded base64 correctly', () => {
    expect(text({ body_type: 'BINARY', request_body: 'QQ==' })).toContain('file 1 #');
    expect(text({ body_type: 'BINARY', request_body: 'QUI=' })).toContain('file 2 #');
  });

  it('hides file form fields but keeps text ones', () => {
    const printed = text({
      body_type: 'FORM_DATA',
      form_fields: [
        { key: 'note', type: 'TEXT', value: 'hello' },
        { key: 'doc', type: 'FILE', value: 'QUJD', filename: 'doc.txt', content_type: 'text/plain' },
      ],
    });
    expect(printed).toContain('"hello"');
    expect(printed).toContain('file 3 #');
    expect(printed).not.toContain('QUJD');
  });

  it('accepts a file field without content, which the backend omits', () => {
    const field = { key: 'doc', type: 'FILE' } as NonNullable<ApiCallTemplateContent['form_fields']>[number];
    expect(text({ body_type: 'FORM_DATA', form_fields: [field] })).toContain('file 0 #');
  });
});
