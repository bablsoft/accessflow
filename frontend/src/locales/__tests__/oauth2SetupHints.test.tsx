import { describe, expect, it } from 'vitest';
import { render } from '@testing-library/react';
import { Trans } from 'react-i18next';
import i18n, { SUPPORTED_LANGUAGES } from '../../i18n';

const HTML_ENTITY = /&(?:[a-z]+|#\d+|#x[0-9a-f]+);/i;
const HINT_PROVIDERS = [
  'google',
  'github',
  'microsoft',
  'gitlab',
  'github_enterprise',
  'gitlab_enterprise',
] as const;

function collectStrings(tree: unknown, prefix = ''): Array<[string, string]> {
  if (typeof tree === 'string') return [[prefix, tree]];
  if (tree === null || typeof tree !== 'object') return [];
  return Object.entries(tree as Record<string, unknown>).flatMap(([key, value]) =>
    collectStrings(value, prefix ? `${prefix}.${key}` : key),
  );
}

describe('OAuth2 setup hints', () => {
  it.each(SUPPORTED_LANGUAGES)('%s renders literal arrows, not HTML entities', (lng) => {
    const t = i18n.getFixedT(lng);
    for (const provider of HINT_PROVIDERS) {
      const { container, unmount } = render(
        <Trans
          t={t}
          i18nKey={`admin.oauth2.setup_intro.${provider}`}
          components={{ console: <a href="https://example.test" /> }}
        />,
      );
      const text = container.textContent ?? '';
      expect(text, `${lng} ${provider}`).toContain('→');
      expect(text, `${lng} ${provider}`).not.toMatch(HTML_ENTITY);
      unmount();
    }
  });

  it.each(SUPPORTED_LANGUAGES)('%s contains no HTML entities in any string', (lng) => {
    const bundle = i18n.getResourceBundle(lng, 'translation') as unknown;
    const offenders = collectStrings(bundle)
      .filter(([, value]) => HTML_ENTITY.test(value))
      .map(([key]) => key);
    expect(offenders).toEqual([]);
  });

  it('renders the Microsoft client-secret tooltip with a plain ampersand', () => {
    const text = i18n.getFixedT('en')('admin.oauth2.client_secret_tooltip.microsoft');
    expect(text).toContain('Certificates & secrets');
  });
});
