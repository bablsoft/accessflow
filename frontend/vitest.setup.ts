import '@testing-library/jest-dom/vitest';
import './src/i18n';

// Always stub window.matchMedia to "no query matches" (the desktop layout).
// jsdom 31.2+ ships a real one that evaluates against its 1024px viewport, so
// leaving it in place would render every responsive page in its tablet layout.
if (typeof window !== 'undefined') {
  Object.defineProperty(window, 'matchMedia', {
    writable: true,
    configurable: true,
    value: (query: string) => ({
      matches: false,
      media: query,
      onchange: null,
      addListener: () => {},
      removeListener: () => {},
      addEventListener: () => {},
      removeEventListener: () => {},
      dispatchEvent: () => false,
    }),
  });
}

// jsdom does not implement ResizeObserver, used by Ant Design's Dropdown,
// List virtualization, and a few other rc-component primitives.
if (typeof globalThis.ResizeObserver === 'undefined') {
  class ResizeObserverPolyfill {
    observe() {}
    unobserve() {}
    disconnect() {}
  }
  (globalThis as unknown as { ResizeObserver: typeof ResizeObserverPolyfill })
    .ResizeObserver = ResizeObserverPolyfill;
}
