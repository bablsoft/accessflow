# Frontend accessibility

**When to use:** Any new or changed interactive UI — a button, a clickable row or card, a custom
widget that opens or collapses, a status indicator, an animation, content that updates in place.
**Canonical example:** `frontend/src/components/dashboard/StatTile.tsx:58` (a non-button element
made fully keyboard-operable) and `frontend/src/components/common/Sidebar.tsx:451` (a disclosure
button)
**Tests:** `frontend/src/components/dashboard/StatTile.test.tsx` (keyboard activation and the
localized name), `frontend/src/components/layout/__tests__/layout.test.tsx` (`onRowActivate`)
**Related:** [frontend-page.md](frontend-page.md), [frontend-form.md](frontend-form.md),
[e2e-spec.md](e2e-spec.md), `docs/06-frontend.md`

The target is WCAG 2.2 level AA. Nothing lints this: there is no `eslint-plugin-jsx-a11y` and no
axe run in the e2e suite, so this checklist and review are the only gate.

Ant Design carries most of the load — `Button`, `Modal`, `Drawer`, `Select`, `Tabs`, `Table` and
`Form.Item` are keyboard-operable and labelled when used as designed. The rules below are about
the places where the app steps outside those components.

## Shape

**Icon-only button** — the accessible name is an `aria-label` through `t()`. Every icon-only
`Button` in `src/` has one today:

```tsx
<Button
  type="text"
  icon={<EditOutlined />}
  aria-label={t('datasources.settings.masking.edit')}
  onClick={() => openEdit(row)}
/>
```

**A clickable element that is not a `<button>` or `<a>`** — prefer the real element. When the
markup cannot be one (a tile that contains other content), give it all four parts, as `StatTile`
does:

```tsx
<div
  role="button"
  tabIndex={0}
  aria-label={t('dashboard.stat_open', { label })}
  onClick={onOpen}
  onKeyDown={(e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      onOpen();
    }
  }}
>
```

**Clickable table rows** — pass `onRowActivate` to `DataTable`
(`frontend/src/components/layout/DataTable.tsx:17`); it adds the `tabIndex` and the Enter handler
and ignores clicks that land on a nested control. Do not hand-roll `onRow={{ onClick }}`.

**Clickable card** — a real link stretched over the card, as on
`frontend/src/pages/datasources/DatasourceListPage.tsx:127`, not an `onClick` on the card.

**Disclosure (expand / collapse)** — a real `<button>` with `aria-expanded` and `aria-controls`
pointing at the id of the region it shows.

**Confirmation popup** — `Popconfirm` from `frontend/src/components/common/Popconfirm.tsx`, never the
one from `antd` (ESLint refuses it). It moves the focus to Cancel, gives it back on close, and hands it
on when the trigger goes away with what it deleted.

**Status that changes without navigation** — `role="status"` or `aria-live="polite"` for progress
and counts (`frontend/src/components/layout/FilterBar.tsx:29`); `role="alert"` only for an error
the user must act on (`frontend/src/components/dashboard/WidgetError.tsx:20`).

## Required (acceptance checklist)

- [ ] Every icon-only control has an `aria-label` through `t()`. A `Tooltip` is not an accessible
      name — it is shown on hover and focus only.
- [ ] No `onClick` on a `div`, `span`, `li` or `tr` unless it also has a `role`, `tabIndex={0}`,
      an Enter/Space key handler and an accessible name — or is one of the shared components above.
      (`onClick={(e) => e.stopPropagation()}` on a wrapper is not an interaction and is fine.)
- [ ] Everything that can be clicked can be reached with Tab and activated from the keyboard, and
      shows the global `:focus-visible` outline (`frontend/src/styles/globals.css:51`). Never
      remove an outline without replacing it.
- [ ] A control inside a `Form.Item` with no `label`, or outside a `Form.Item` altogether (a
      filter-bar `Select`, a search `Input`), has an `aria-label`. A placeholder is not a label.
- [ ] Status, risk and severity are never conveyed by colour alone — the pills render the
      translated label next to the dot (`frontend/src/components/common/StatusPill.tsx:11`). A new
      indicator needs text or an icon with an accessible name as well.
- [ ] A custom widget that opens or collapses exposes `aria-expanded` and `aria-controls`.
- [ ] A result that appears without a page change (a saved hint, a count, an inline error) is in a
      `role="status"` / `aria-live` / `role="alert"` region.
- [ ] A control that disappears when it is used hands its focus on first, or the focus falls to the
      page. `rememberFocusPlace` in `frontend/src/utils/focus.ts` finds the place.
- [ ] Headings keep their order: `PageHeader` renders the page's one `h1`, section components
      render `h2`. Do not pick a heading level for its size.
- [ ] Decorative images and icons are hidden from assistive technology (`alt=""` or
      `aria-hidden`); an image that carries information has a translated `alt`.
- [ ] New motion goes through `src/motion/` or CSS transitions, both of which already honour
      `prefers-reduced-motion` (`frontend/src/motion/useEnterAnimation.ts:13`,
      `frontend/src/styles/globals.css:149`). A hand-written `element.animate` or `requestAnimationFrame`
      loop must check the media query itself.
- [ ] A pointer target is at least 24×24 CSS px, or has enough spacing around it that the 24 px
      circles of neighbouring targets do not overlap (WCAG 2.2 SC 2.5.8).
- [ ] Changing an `aria-label` or visible label that an e2e spec selects on updates the spec in
      the same commit — accessible names double as selectors (see [e2e-spec.md](e2e-spec.md)).

## Anti-patterns

- **`<div onClick={…}>` as a button** → unreachable by keyboard and announced as plain text. It
  works for every mouse user, so nobody notices.
- **`role="button"` without `tabIndex` and a key handler** → announced as a button that cannot be
  focused or pressed.
- **`<Tooltip title={t('…')}><Button icon={…} /></Tooltip>` with no `aria-label`** → the button
  has no name until the tooltip is open.
- **`aria-label` on a `div` or `span` with no role** → ignored by most screen readers; label the
  interactive element, or give the container a role.
- **`aria-hidden` on something focusable, or a positive `tabIndex`** → focus lands on an element
  the screen reader cannot see, or jumps around the page.
- **`role="alert"` for routine updates** → interrupts the user every time; use `role="status"`.
- **A hand-rolled focus trap, or `focus-trap-react`, around a dialog** → `Modal` and `Drawer`
  already trap focus and restore it to the trigger on close; a second trap fights the first.
- **A literal `aria-label="Close"`** → untranslated, and a frontend non-negotiable besides.

## Extending

Building a widget Ant Design does not provide (a tree, a combobox, a tab strip): follow the
keyboard model the WAI-ARIA Authoring Practices give for that role, put it in
`src/components/layout/` or `src/components/common/` so the handling is written once, and test the
keyboard path as `StatTile.test.tsx` does — not only the click.

Adding automated checks (an axe pass in a Playwright spec, `eslint-plugin-jsx-a11y`) would turn
part of this checklist into a gate. Until one exists, do not assume a clean lint run says anything
about accessibility.
