import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { ResizeHandle } from './ResizeHandle';

function setup(props: Partial<React.ComponentProps<typeof ResizeHandle>> = {}) {
  const onChange = vi.fn();
  render(
    <div>
      <ResizeHandle
        value={240}
        min={180}
        max={520}
        initial={240}
        side="start"
        onChange={onChange}
        label="Resize the schema panel"
        {...props}
      />
    </div>,
  );
  return { onChange, handle: screen.getByRole('separator', { name: 'Resize the schema panel' }) };
}

describe('ResizeHandle', () => {
  it('exposes the width and its limits to assistive technology', () => {
    const { handle } = setup({ className: 'extra' });
    expect(handle).toHaveAttribute('aria-orientation', 'vertical');
    expect(handle).toHaveAttribute('aria-valuenow', '240');
    expect(handle).toHaveAttribute('aria-valuemin', '180');
    expect(handle).toHaveAttribute('aria-valuemax', '520');
    expect(handle).toHaveAttribute('tabindex', '0');
    expect(handle).toHaveClass('af-resize-handle', 'extra');
  });

  it('grows a start-side panel when dragged right and stops when released', () => {
    const { handle, onChange } = setup();
    fireEvent.pointerDown(handle, { button: 0, clientX: 100, pointerId: 1 });
    fireEvent.pointerMove(handle, { clientX: 160, pointerId: 1 });
    expect(onChange).toHaveBeenLastCalledWith(300);
    fireEvent.pointerUp(handle, { pointerId: 1 });
    fireEvent.pointerMove(handle, { clientX: 400, pointerId: 1 });
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it('shrinks an end-side panel when dragged right', () => {
    const { handle, onChange } = setup({ side: 'end', value: 340, min: 280, max: 640 });
    fireEvent.pointerDown(handle, { button: 0, clientX: 500, pointerId: 1 });
    fireEvent.pointerMove(handle, { clientX: 530, pointerId: 1 });
    expect(onChange).toHaveBeenLastCalledWith(310);
    fireEvent.pointerCancel(handle, { pointerId: 1 });
  });

  it('clamps a drag to the limits', () => {
    const { handle, onChange } = setup();
    fireEvent.pointerDown(handle, { button: 0, clientX: 100, pointerId: 1 });
    fireEvent.pointerMove(handle, { clientX: 900, pointerId: 1 });
    expect(onChange).toHaveBeenLastCalledWith(520);
    fireEvent.pointerMove(handle, { clientX: -900, pointerId: 1 });
    expect(onChange).toHaveBeenLastCalledWith(180);
  });

  it('ignores a non-primary button and a move without a drag', () => {
    const { handle, onChange } = setup();
    fireEvent.pointerDown(handle, { button: 2, clientX: 100, pointerId: 1 });
    fireEvent.pointerMove(handle, { clientX: 200, pointerId: 1 });
    fireEvent.pointerUp(handle, { pointerId: 1 });
    expect(onChange).not.toHaveBeenCalled();
  });

  it('starts from the width on screen when CSS capped the stored one', () => {
    const { handle, onChange } = setup({ value: 520 });
    const parent = handle.parentElement as HTMLElement;
    parent.getBoundingClientRect = () => ({ left: 200, right: 1200, width: 1000 }) as DOMRect;
    handle.getBoundingClientRect = () => ({ left: 496, width: 8 }) as DOMRect;
    fireEvent.pointerDown(handle, { button: 0, clientX: 500, pointerId: 1 });
    fireEvent.pointerMove(handle, { clientX: 480, pointerId: 1 });
    expect(onChange).toHaveBeenLastCalledWith(280);
  });

  it('measures an end-side panel from the right edge of its parent', () => {
    const { handle, onChange } = setup({ side: 'end', value: 640, min: 280, max: 640 });
    const parent = handle.parentElement as HTMLElement;
    parent.getBoundingClientRect = () => ({ left: 200, right: 1200, width: 1000 }) as DOMRect;
    handle.getBoundingClientRect = () => ({ left: 796, width: 8 }) as DOMRect;
    fireEvent.keyDown(handle, { key: 'ArrowLeft' });
    expect(onChange).toHaveBeenLastCalledWith(416);
  });

  it('resizes from the keyboard and resets on double-click', () => {
    const { handle, onChange } = setup();
    fireEvent.keyDown(handle, { key: 'ArrowRight' });
    expect(onChange).toHaveBeenLastCalledWith(256);
    fireEvent.keyDown(handle, { key: 'ArrowLeft' });
    expect(onChange).toHaveBeenLastCalledWith(224);
    fireEvent.keyDown(handle, { key: 'Home' });
    expect(onChange).toHaveBeenLastCalledWith(180);
    fireEvent.keyDown(handle, { key: 'End' });
    expect(onChange).toHaveBeenLastCalledWith(520);
    onChange.mockClear();
    fireEvent.keyDown(handle, { key: 'a' });
    expect(onChange).not.toHaveBeenCalled();
    fireEvent.doubleClick(handle);
    expect(onChange).toHaveBeenLastCalledWith(240);
  });

  it('lets the owner decide what a double-click restores', () => {
    const onReset = vi.fn();
    const { handle, onChange } = setup({ onReset });
    fireEvent.doubleClick(handle);
    expect(onReset).toHaveBeenCalledOnce();
    expect(onChange).not.toHaveBeenCalled();
  });
});
