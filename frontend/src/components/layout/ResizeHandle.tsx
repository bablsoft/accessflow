import { useRef, type KeyboardEvent, type PointerEvent } from 'react';
import './layout.css';

interface ResizeHandleProps {
  /** The panel's stored width in px. */
  value: number;
  min: number;
  max: number;
  /** Width restored by a double-click. */
  initial: number;
  /** `start`: the panel is left of the handle, so dragging right grows it. `end`: the reverse. */
  side: 'start' | 'end';
  onChange: (width: number) => void;
  /** Called on a double-click instead of restoring `initial`, for a panel that can size itself. */
  onReset?: () => void;
  /** Accessible name — pass a translated string. */
  label: string;
  className?: string;
}

const KEY_STEP = 16;

/**
 * A draggable vertical divider for a fixed-width side panel. Pointer drag, arrow keys
 * (Home / End jump to the limits) and double-click to reset; the owner stores the width.
 *
 * The owner positions the handle on the panel's inner edge, with the panel flush against the
 * same side of the handle's parent. A gesture then starts from the width actually on screen,
 * which CSS may have capped below the stored `value`.
 */
export function ResizeHandle({
  value,
  min,
  max,
  initial,
  side,
  onChange,
  onReset,
  label,
  className,
}: ResizeHandleProps) {
  const drag = useRef<{ x: number; width: number } | null>(null);
  const direction = side === 'start' ? 1 : -1;
  const clamp = (width: number) => Math.min(max, Math.max(min, Math.round(width)));
  const rendered = (handle: HTMLElement) => {
    const parent = handle.parentElement?.getBoundingClientRect();
    if (!parent || parent.width === 0) return value;
    const box = handle.getBoundingClientRect();
    const centre = box.left + box.width / 2;
    return side === 'start' ? centre - parent.left : parent.right - centre;
  };

  const onPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return;
    e.preventDefault();
    drag.current = { x: e.clientX, width: rendered(e.currentTarget) };
    e.currentTarget.setPointerCapture?.(e.pointerId);
  };
  const onPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    const start = drag.current;
    if (!start) return;
    onChange(clamp(start.width + (e.clientX - start.x) * direction));
  };
  const endDrag = (e: PointerEvent<HTMLDivElement>) => {
    if (!drag.current) return;
    drag.current = null;
    e.currentTarget.releasePointerCapture?.(e.pointerId);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const current = rendered(e.currentTarget);
    let next: number;
    if (e.key === 'ArrowRight') next = current + KEY_STEP * direction;
    else if (e.key === 'ArrowLeft') next = current - KEY_STEP * direction;
    else if (e.key === 'Home') next = min;
    else if (e.key === 'End') next = max;
    else return;
    e.preventDefault();
    onChange(clamp(next));
  };

  return (
    <div
      role="separator"
      aria-orientation="vertical"
      aria-label={label}
      aria-valuenow={clamp(value)}
      aria-valuemin={min}
      aria-valuemax={max}
      tabIndex={0}
      title={label}
      className={`af-resize-handle${className ? ` ${className}` : ''}`}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={endDrag}
      onPointerCancel={endDrag}
      onDoubleClick={() => (onReset ? onReset() : onChange(initial))}
      onKeyDown={onKeyDown}
    />
  );
}
