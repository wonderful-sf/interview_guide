import { useId, useLayoutEffect, useRef, type ReactNode } from 'react';
import { motion, useReducedMotion } from 'framer-motion';

interface ModalProps {
  open: boolean;
  title: string;
  onClose: () => void;
  children: ReactNode;
  busy?: boolean;
  widthClass?: string;
}

export default function Modal({ open, title, onClose, children, busy = false, widthClass = 'max-w-lg' }: ModalProps) {
  const dialogRef = useRef<HTMLDialogElement>(null);
  const backdropPressed = useRef(false);
  const titleId = useId();
  const reduceMotion = useReducedMotion();

  useLayoutEffect(() => {
    const dialog = dialogRef.current;
    if (!open || !dialog) return;
    dialog.showModal();
    return () => {
      backdropPressed.current = false;
      dialog.close();
    };
  }, [open]);

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby={titleId}
      onCancel={event => {
        event.preventDefault();
        if (!busy) onClose();
      }}
      className="fixed inset-0 m-0 size-full max-h-none max-w-none overflow-y-auto overscroll-contain bg-transparent p-0 backdrop:bg-black/50 backdrop:backdrop-blur-sm"
    >
      {open && (
        <div
          className="grid min-h-full place-items-center p-4"
          onPointerDownCapture={event => {
            backdropPressed.current = event.button === 0 && event.target === event.currentTarget && !busy;
          }}
          onPointerUpCapture={event => {
            if (event.target !== event.currentTarget) backdropPressed.current = false;
          }}
          onPointerCancel={() => {
            backdropPressed.current = false;
          }}
          onClick={event => {
            const shouldClose = backdropPressed.current && event.target === event.currentTarget && !busy;
            backdropPressed.current = false;
            if (shouldClose) onClose();
          }}
        >
          <motion.div
            initial={reduceMotion ? false : { opacity: 0, scale: 0.97, y: 12 }}
            animate={{ opacity: 1, scale: 1, y: 0 }}
            transition={{ duration: 0.18 }}
            className={`w-full min-w-0 rounded-2xl bg-white p-5 shadow-2xl sm:p-6 dark:bg-slate-800 ${widthClass}`}
          >
            <h2 id={titleId} className="mb-5 text-xl font-bold text-slate-900 dark:text-white">{title}</h2>
            {children}
          </motion.div>
        </div>
      )}
    </dialog>
  );
}
