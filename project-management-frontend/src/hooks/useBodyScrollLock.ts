import { useEffect } from 'react';

let owners = 0;
let originalOverflow = '';

export function useBodyScrollLock(active: boolean) {
  useEffect(() => {
    if (!active) return;
    if (owners === 0) {
      originalOverflow = document.body.style.overflow;
      document.body.style.overflow = 'hidden';
    }
    owners += 1;
    return () => {
      owners -= 1;
      if (owners === 0) document.body.style.overflow = originalOverflow;
    };
  }, [active]);
}
