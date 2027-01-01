/** Writes text to the clipboard. `false` when the browser has no clipboard API or refuses. */
export async function copyText(text: string): Promise<boolean> {
  try {
    // Typed as always present, but missing outside a secure context; the call then throws.
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}
