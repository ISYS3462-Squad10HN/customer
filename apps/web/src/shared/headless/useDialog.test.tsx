import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { useDialog } from './useDialog';

test('RS-115-D1: gives each dialog a separate accessible name', () => {
  const collect = vi.fn<(id: string) => void>();

  function Example({ title }: { title: string }) {
    const { dialogProps, titleId } = useDialog();
    collect(titleId);
    return (
      <dialog {...dialogProps}>
        <h2 id={titleId}>{title}</h2>
      </dialog>
    );
  }

  const markup = renderToStaticMarkup(
    <>
      <Example title="Filters" />
      <Example title="Cancellation" />
    </>,
  );
  const [first, second] = collect.mock.calls.map(([id]) => id);

  expect(first).toBeTruthy();
  expect(first).not.toBe(second);
  expect(markup).toContain(`aria-labelledby="${first}"`);
  expect(markup).toContain(`id="${second}">Cancellation</h2>`);
});

test('RS-115-D2: opens and closes a native modal safely', () => {
  const collect = vi.fn<(dialog: ReturnType<typeof useDialog>) => void>();

  function Example() {
    collect(useDialog());
    return null;
  }

  renderToStaticMarkup(<Example />);
  const control = collect.mock.lastCall![0];
  const trigger = { focus: vi.fn() };
  const modal = {
    open: false,
    showModal: vi.fn(() => {
      modal.open = true;
    }),
    close: vi.fn(() => {
      modal.open = false;
    }),
  };

  control.openDialog(trigger as unknown as HTMLElement);
  control.closeDialog();
  expect(trigger.focus).not.toHaveBeenCalled();

  control.dialogProps.ref.current = modal as unknown as HTMLDialogElement;
  control.openDialog();
  control.closeDialog();
  control.openDialog(trigger as unknown as HTMLElement);
  control.openDialog(trigger as unknown as HTMLElement);
  expect(trigger.focus).toHaveBeenCalledOnce();
  expect(modal.showModal).toHaveBeenCalledTimes(2);

  control.closeDialog();
  expect(modal.close).toHaveBeenCalledTimes(2);
  expect(modal.open).toBe(false);
});
