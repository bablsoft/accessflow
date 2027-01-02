import { useEffect, useRef, type RefObject } from 'react';

/** Whether the component is still on screen, for an answer that may arrive after it is gone. */
export function useMountedRef(): RefObject<boolean> {
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  return mounted;
}
