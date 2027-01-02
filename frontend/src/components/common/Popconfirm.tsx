import { useEffect, useEffectEvent, useId, useLayoutEffect, useRef, useState } from 'react';
import type { KeyboardEvent, ReactElement, ReactNode } from 'react';
import { Popconfirm as AntdPopconfirm } from 'antd';
import type { GetRef, PopconfirmProps as AntdPopconfirmProps } from 'antd';
import { ignoreHeldEnter, rememberFocusPlace } from '@/utils/focus';

export interface PopconfirmProps
  extends Omit<
    AntdPopconfirmProps,
    'title' | 'description' | 'children' | 'showCancel' | 'defaultOpen' | 'motion'
  > {
  title: ReactNode;
  description?: ReactNode;
  /** One element that takes a ref and can have the focus, such as a `Button`. */
  children: ReactElement;
}

/**
 * Ant Design's `Popconfirm` for the keyboard: it mounts its popup at the end of the page and leaves
 * the focus on the trigger, out of reach of Tab. Here the focus moves to Cancel when the popup
 * opens and back to the trigger when it closes. A trigger that goes away with what it deleted
 * hands the focus to its neighbour. An `onConfirm` that moves the focus itself has the last word.
 */
export function Popconfirm({
  title,
  description,
  open: controlledOpen,
  onOpenChange,
  afterOpenChange,
  okButtonProps,
  cancelButtonProps,
  children,
  ...rest
}: PopconfirmProps) {
  const id = useId();
  const cancelId = `${id}-cancel`;
  const [innerOpen, setInnerOpen] = useState(false);
  const open = controlledOpen ?? innerOpen;
  const antdRef = useRef<GetRef<typeof AntdPopconfirm>>(null);
  const titleRef = useRef<HTMLSpanElement>(null);

  const focusIsInside = () =>
    titleRef.current?.closest('[role="tooltip"]')?.contains(document.activeElement) ?? false;

  const focusCancel = () => {
    if (focusIsInside()) return;
    ignoreHeldEnter();
    document.getElementById(cancelId)?.focus({ preventScroll: true });
  };
  const onOpened = useEffectEvent(focusCancel);

  useEffect(() => {
    if (!open) return;
    // Ant Design still hides the popup at this point; on the next frame it is fading in.
    const frame = requestAnimationFrame(() => onOpened());
    return () => cancelAnimationFrame(frame);
  }, [open]);

  useLayoutEffect(
    () => () => {
      const trigger = antdRef.current?.nativeElement;
      if (trigger && (trigger === document.activeElement || focusIsInside())) {
        queueMicrotask(rememberFocusPlace(trigger));
      }
    },
    [],
  );

  const changeOpen = (next: boolean) => {
    // A click on the question leaves the focus nowhere.
    if (!next && (focusIsInside() || document.activeElement === document.body)) {
      ignoreHeldEnter();
      antdRef.current?.nativeElement.focus({ preventScroll: true });
    }
    setInnerOpen(next);
    onOpenChange?.(next);
  };

  // Tab past either end leaves the popup as if it came right after its trigger in the page.
  const onCancelKeyDown = (e: KeyboardEvent<HTMLElement>) => {
    cancelButtonProps?.onKeyDown?.(e);
    if (e.key === 'Tab' && e.shiftKey) {
      e.preventDefault();
      changeOpen(false);
    }
  };
  const onOkKeyDown = (e: KeyboardEvent<HTMLElement>) => {
    okButtonProps?.onKeyDown?.(e);
    // Not cancelled: the browser goes on from the trigger, which has the focus by then.
    if (e.key === 'Tab' && !e.shiftKey) changeOpen(false);
  };

  return (
    <AntdPopconfirm
      {...rest}
      ref={antdRef}
      open={open}
      onOpenChange={changeOpen}
      // Closes without a fade. Until one ended, its buttons would still be Tab stops, and it would
      // still take the Escape meant for the drawer or modal under it.
      motion={open ? undefined : { motionName: '' }}
      afterOpenChange={(next) => {
        // A busy page can still hide it on that frame; the end of the fade is late but certain.
        if (next) focusCancel();
        afterOpenChange?.(next);
      }}
      title={
        <span ref={titleRef} id={`${id}-title`}>
          {title}
        </span>
      }
      description={description && <span id={`${id}-description`}>{description}</span>}
      okButtonProps={{ ...okButtonProps, onKeyDown: onOkKeyDown }}
      cancelButtonProps={{
        ...cancelButtonProps,
        id: cancelId,
        // The focus skips the question, so a screen reader reads it with the button.
        'aria-describedby': description ? `${id}-title ${id}-description` : `${id}-title`,
        onKeyDown: onCancelKeyDown,
      }}
    >
      {children}
    </AntdPopconfirm>
  );
}
