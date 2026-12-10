import { useId, useRef } from 'react';

export function useDialog() {
  const dialogRef = useRef<HTMLDialogElement>(null);
  const titleId = useId();

  function openDialog(trigger?: HTMLElement) {
    const dialog = dialogRef.current;
    if (!dialog || dialog.open) {
      return;
    }

    // Native showModal takes care of modal focus, Escape and focus restoration.
    trigger?.focus();
    dialog.showModal();
  }

  function closeDialog() {
    dialogRef.current?.close();
  }

  return {
    titleId,
    dialogProps: { ref: dialogRef, 'aria-labelledby': titleId },
    openDialog,
    closeDialog,
  };
}
