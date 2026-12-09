import { createPortal } from 'react-dom';
import { useBodyScrollLock } from '../../hooks/useBodyScrollLock';
import React, { useEffect } from 'react';
import { X } from 'lucide-react';
import { cn } from '../../utils/helpers';

interface ModalProps {
  isOpen: boolean;
  onClose: () => void;
  title?: string;
  children: React.ReactNode;
  size?: 'sm' | 'md' | 'lg' | 'xl';
  closeOnOverlayClick?: boolean;
}

const Modal: React.FC<ModalProps> = ({
  isOpen,
  onClose,
  title,
  children,
  size = 'md',
  closeOnOverlayClick = true,
}) => {
  useBodyScrollLock(isOpen);
  useEffect(() => {
    const handleEscape = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
    };

    if (isOpen) {
      document.addEventListener('keydown', handleEscape);
    }

    return () => {
      document.removeEventListener('keydown', handleEscape);
    };
  }, [isOpen, onClose]);

  if (!isOpen) return null;

  const sizes = {
    sm: 'max-w-md',
    md: 'max-w-lg',
    lg: 'max-w-2xl',
    xl: 'max-w-4xl',
  };

  return createPortal(
    <div className="fixed inset-0 z-[150] overflow-y-auto overscroll-contain">
      <div className="flex min-h-full items-center justify-center p-2 sm:p-4">
        {/* Overlay */}
        <div
          className="fixed inset-0 bg-black bg-opacity-50 transition-opacity"
          onClick={closeOnOverlayClick ? onClose : undefined}
        />

        {/* Modal */}
        <div
          role="dialog"
          aria-modal="true"
          aria-label={title}
          className={cn(
            'relative z-10 flex min-w-0 max-h-[calc(var(--app-viewport-height)-1rem)] sm:max-h-[calc(var(--app-viewport-height)-2rem)] w-full flex-col rounded-lg bg-white dark:bg-gray-800 shadow-xl transition-all',
            sizes[size]
          )}
        >
          {/* Header */}
          {(title || closeOnOverlayClick) && (
            <div className="flex shrink-0 items-center justify-between gap-3 border-b border-gray-200 dark:border-gray-700 px-4 py-4 sm:px-6">
              {title && (
                <h3 className="min-w-0 text-lg font-semibold text-gray-900 dark:text-white">
                  {title}
                </h3>
              )}
              {closeOnOverlayClick && (
                <button
                  onClick={onClose}
                  aria-label="Close dialog"
                  className="shrink-0 rounded-md p-1 text-gray-400 hover:text-gray-500 dark:hover:text-gray-300 focus:outline-none focus:ring-2 focus:ring-primary-500"
                >
                  <X className="h-5 w-5" />
                </button>
              )}
            </div>
          )}

          {/* Content */}
          <div className="min-h-0 overflow-y-auto px-4 py-4 sm:px-6">{children}</div>
        </div>
      </div>
    </div>,
    document.body,
  );
};

export default Modal;