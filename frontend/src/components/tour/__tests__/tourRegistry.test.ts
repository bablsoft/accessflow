import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { AuthUser } from '@/api/auth';
import i18n from '@/i18n';
import en from '@/locales/en.json';
import { SYSTEM_ROLE_PERMISSIONS } from '@/mocks/systemRolePermissions';
import { tourAnchor } from '../tourAnchor';
import { findAnchor, pageReady, resolveSteps, TOURS, toursFor, type TourDef } from '../tourRegistry';

const tours = Object.values(TOURS);
const steps = tours.flatMap((tour) => tour.steps);

const text = (key: string): unknown =>
  key.split('.').reduce<unknown>((node, part) => (node as Record<string, unknown>)?.[part], en);

const def: TourDef = {
  id: 'dashboard',
  route: '/dashboard',
  navId: 'dashboard',
  steps: ['one', 'two', 'three'].map((anchor) => ({ anchor, titleKey: 't', bodyKey: 'b' })),
};

function place(anchor: string, width: number, height: number): HTMLElement {
  const element = document.createElement('div');
  Object.entries(tourAnchor(anchor)).forEach(([name, value]) => element.setAttribute(name, value));
  element.getBoundingClientRect = () => ({ width, height }) as DOMRect;
  document.body.append(element);
  return element;
}

const user = (permissions: string[]): AuthUser => ({
  id: 'u-1',
  email: 'dana@example.com',
  display_name: 'Dana',
  role: 'Custom',
  role_id: null,
  permissions,
  auth_provider: 'LOCAL',
  totp_enabled: false,
  platform_admin: false,
  preferred_language: null,
});

describe('TOURS', () => {
  it('uses each anchor once', () => {
    const anchors = steps.map(({ anchor }) => anchor);
    expect(new Set(anchors).size).toBe(anchors.length);
  });

  it('is keyed by the id of the tour', () => {
    Object.entries(TOURS).forEach(([id, tour]) => expect(tour.id).toBe(id));
  });

  it('waits for an anchor of its own', () => {
    tours.forEach(({ waitFor, steps: own }) => {
      if (waitFor) expect(own.map(({ anchor }) => anchor)).toContain(waitFor);
    });
  });

  it.each([
    ...steps.flatMap(({ titleKey, bodyKey }) => [titleKey, bodyKey]),
    ...tours.map(({ id }) => `tour.${id}.name`),
  ])('has a text for %s', (key) => {
    expect(text(key)).toEqual(expect.any(String));
  });
});

describe('resolveSteps', () => {
  beforeEach(() => document.body.replaceChildren());
  afterEach(() => document.body.replaceChildren());

  it('keeps the order of the tour, whatever the order on the page', () => {
    place('three', 10, 10);
    place('one', 10, 10);
    expect(resolveSteps(def).map(({ anchor }) => anchor)).toEqual(['one', 'three']);
  });

  it.each([
    [0, 0],
    [0, 10],
    [10, 0],
  ])('drops an anchor of %i by %i', (width, height) => {
    place('one', width, height);
    place('two', 10, 10);
    expect(resolveSteps(def).map(({ anchor }) => anchor)).toEqual(['two']);
    expect(findAnchor('one')).toBeNull();
  });

  it('looks inside the given root only', () => {
    place('one', 10, 10);
    expect(resolveSteps(def, document.createElement('div'))).toEqual([]);
  });
});

describe('pageReady', () => {
  afterEach(() => document.body.replaceChildren());

  it('looks at the first anchor, or at the one the tour names', () => {
    place('two', 10, 10);
    expect(pageReady(def)).toBe(false);
    expect(pageReady({ ...def, waitFor: 'two' })).toBe(true);
    place('one', 0, 0);
    expect(pageReady(def)).toBe(false);
  });

  it('takes an anchor that still shows a skeleton for loading', () => {
    const element = place('one', 10, 10);
    element.innerHTML = '<div class="ant-skeleton"></div>';
    expect(pageReady(def)).toBe(false);
    element.replaceChildren();
    expect(pageReady(def)).toBe(true);
  });

  it('is never true for a tour without steps', () => {
    expect(pageReady({ ...def, steps: [] })).toBe(false);
  });
});

describe('toursFor', () => {
  it.each([
    ['an analyst, who has no review queue', SYSTEM_ROLE_PERMISSIONS.ANALYST, ['dashboard', 'editor']],
    ['an administrator', SYSTEM_ROLE_PERMISSIONS.ADMIN, ['dashboard', 'editor', 'reviews']],
    ['a role that only reviews, whose sidebar has no Dashboard entry', ['QUERY_REVIEW'], ['dashboard', 'reviews']],
    ['an auditor, who has no dashboard', SYSTEM_ROLE_PERMISSIONS.AUDITOR, []],
  ])('follows the pages of %s', (_who, permissions, ids) => {
    expect(toursFor(user(permissions), i18n.t).map(({ id }) => id)).toEqual(ids);
  });
});
