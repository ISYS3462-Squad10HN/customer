import type { FormEventHandler, MouseEventHandler } from 'react';
import { useDialog } from '../../shared/headless/useDialog';

type EventAdminActions = {
  blocked: boolean;
  onSubmit: FormEventHandler<HTMLFormElement>;
  onRemove?: () => void;
};

export function useEventAdminActions({
  blocked,
  onSubmit,
  onRemove,
}: EventAdminActions) {
  const { dialogProps, titleId, openDialog, closeDialog } = useDialog();

  const submit: FormEventHandler<HTMLFormElement> = (event) => {
    if (blocked) {
      event.preventDefault();
      return;
    }
    onSubmit(event);
  };

  const askToRemove: MouseEventHandler<HTMLButtonElement> = (click) => {
    if (!blocked) openDialog(click.currentTarget);
  };

  function confirmRemoval() {
    if (blocked || !onRemove || !dialogProps.ref.current?.open) return;
    closeDialog();
    onRemove();
  }

  return {
    dialogProps,
    titleId,
    submit,
    askToRemove,
    closeDialog,
    confirmRemoval,
  };
}
