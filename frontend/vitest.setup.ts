import '@testing-library/jest-dom/vitest';
import { matchMediaAt } from './src/mocks/matchMedia';
import './src/i18n';

// Always stub window.matchMedia to a 1280px desktop. jsdom 31.2+ ships a real one that evaluates
// against its 1024px viewport, which would render every responsive page in its tablet layout.
// A test for another width spies on it with `matchMediaAt(375)`.
if (typeof window !== 'undefined') {
  Object.defineProperty(window, 'matchMedia', {
    writable: true,
    configurable: true,
    value: matchMediaAt(1280),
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
