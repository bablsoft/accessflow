const WIDTH_CONDITION = /\((min|max)-width:\s*([\d.]+)px\)/g;

/** A `window.matchMedia` for a viewport of `width` px. Only width conditions can match. */
export function matchMediaAt(width: number): typeof window.matchMedia {
  return (query) => {
    const conditions = [...query.matchAll(WIDTH_CONDITION)];
    const matches =
      conditions.length > 0 &&
      conditions.every(([, bound, px]) =>
        bound === 'min' ? width >= Number(px) : width <= Number(px),
      );
    return {
      matches,
      media: query,
      onchange: null,
      addEventListener: () => {},
      removeEventListener: () => {},
      dispatchEvent: () => false,
      // Without the deprecated addListener / removeListener, which nothing here calls.
    } as unknown as MediaQueryList;
  };
}
