import { afterEach, describe, expect, it, vi } from 'vitest';
import { copyText } from './clipboard';

const setClipboard = (clipboard: unknown) => vi.stubGlobal('navigator', { clipboard });

describe('copyText', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('writes the text and reports success', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    setClipboard({ writeText });
    await expect(copyText('a\tb')).resolves.toBe(true);
    expect(writeText).toHaveBeenCalledWith('a\tb');
  });

  it('reports a refusal', async () => {
    setClipboard({ writeText: vi.fn().mockRejectedValue(new Error('denied')) });
    await expect(copyText('a')).resolves.toBe(false);
  });

  it('reports a browser without the clipboard API', async () => {
    setClipboard(undefined);
    await expect(copyText('a')).resolves.toBe(false);
  });
});
