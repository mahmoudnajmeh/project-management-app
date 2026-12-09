import { useLayoutEffect, useState } from 'react';
import type { CSSProperties, ReactNode, RefObject } from 'react';
import { createPortal } from 'react-dom';
import { cn } from '../../utils/helpers';

interface FloatingPanelProps {
  anchorRef: RefObject<HTMLElement | null>;
  width?: number;
  onClose: () => void;
  children: ReactNode;
  className?: string;
}

export default function FloatingPanel({ anchorRef, width, onClose, children, className }: FloatingPanelProps) {
  const [position, setPosition] = useState<CSSProperties>({ visibility: 'hidden' });

  useLayoutEffect(() => {
    const anchor = anchorRef.current;
    if (!anchor) return;
    const update = () => {
      const rect = anchor.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) { onClose(); return; }
      const viewport = window.visualViewport;
      const leftEdge = viewport?.offsetLeft ?? 0;
      const topEdge = viewport?.offsetTop ?? 0;
      const viewportWidth = Math.min(viewport?.width ?? document.documentElement.clientWidth, document.documentElement.clientWidth);
      const viewportHeight = viewport?.height ?? window.innerHeight;
      const panelWidth = Math.min(width ?? rect.width, Math.max(0, viewportWidth - 24));
      const top = Math.max(topEdge + 12, Math.min(rect.bottom + 8, topEdge + viewportHeight - 60));
      const next = {
        width: panelWidth,
        left: Math.max(leftEdge + 12, Math.min(rect.right - panelWidth, leftEdge + viewportWidth - panelWidth - 12)),
        top,
        maxHeight: Math.min(384, Math.max(0, topEdge + viewportHeight - top - 12)),
      };
      setPosition(previous => previous.width === next.width && previous.left === next.left
        && previous.top === next.top && previous.maxHeight === next.maxHeight ? previous : next);
    };
    update();
    const observer = new ResizeObserver(update);
    observer.observe(anchor);
    window.addEventListener('resize', update);
    window.addEventListener('scroll', update, true);
    window.visualViewport?.addEventListener('resize', update);
    window.visualViewport?.addEventListener('scroll', update);
    return () => {
      observer.disconnect();
      window.removeEventListener('resize', update);
      window.removeEventListener('scroll', update, true);
      window.visualViewport?.removeEventListener('resize', update);
      window.visualViewport?.removeEventListener('scroll', update);
    };
  }, [anchorRef, width, onClose]);

  useLayoutEffect(() => {
    const handleEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    document.addEventListener('keydown', handleEscape);
    return () => document.removeEventListener('keydown', handleEscape);
  }, [onClose]);

  return createPortal(
    <>
      <div className="fixed inset-0 z-[110]" onClick={onClose} />
      <div style={position} className={cn('fixed z-[111] min-w-0 overflow-y-auto overscroll-contain', className)}>
        {children}
      </div>
    </>,
    document.body,
  );
}
