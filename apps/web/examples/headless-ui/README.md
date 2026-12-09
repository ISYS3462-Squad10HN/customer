# Headless UI examples

[Issue #115](https://github.com/ISYS3462-Squad10HN/customer/issues/115) covers FE-M01 and the frontend separation in FE-U01/U02. The [M1 C4 views](../../../../docs/design/C4-Views.md) and [wireframes](../../../../docs/design/UX-Wireframes.md) identify dialog focus and selectable options as the common behaviours. The examples use synthetic data and stay outside the production entry point. Feature-level reuse is tracked in [#116](https://github.com/ISYS3462-Squad10HN/customer/issues/116).

## Reuse the controls

- [`useDialog`](../../src/shared/headless/useDialog.ts) supplies a ref and accessible title ID for a native `<dialog>`. Spread `dialogProps` on the element, set the visible heading's ID to `titleId`, and pass the opening button to `openDialog(event.currentTarget)`. The native dialog handles modal focus, Escape, and returning focus to the opener. The feature provides its own layout and decides what its buttons do.
- [`useMultiSelect`](../../src/shared/headless/useMultiSelect.ts) takes the selected values and an `onChange` callback. Spread `getOptionProps(value)` on a labelled checkbox. An optional `maxSelected` blocks extra choices while still allowing selected choices to be removed. Use a `fieldset` and `legend` to name the group. The feature owns the values, limits, and submission.
- [Shared styles](../../src/shared/ui/styles.css) define RoomScanner color, typography, spacing, and focus tokens, plus starter button, input, checkbox, and status styles. Search [#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91) and Trips [#99](https://github.com/ISYS3462-Squad10HN/customer/issues/99) can use these styles without sharing feature state or network code.

## Run and verify

From the repository root, run `npm --prefix apps/web ci` and `npm --prefix apps/web run dev` with Node 24. Open `http://localhost:5173/examples/headless-ui/`. Run the web lint, coverage, and build commands in [BOOTSTRAP.md](../../../../BOOTSTRAP.md).

| Case | Expected behaviour |
|---|---|
| **RS-115-D1 / D2** · Dialog [component tests](../../src/shared/headless/useDialog.test.tsx) | Each dialog has its own accessible name. An open modal ignores a second open. |
| **RS-115-S1 / S2 / S3** · Multi-select [component tests](../../src/shared/headless/useMultiSelect.test.ts) | Choices can be added or removed. A second event reporting the same checked state does not toggle it. A two-choice group blocks extra selections without blocking removal. When the review form changes rating bands and replaces the selected values, the hook reflects the new selection. The review form owns which values to clear. |
| **RS-115-B1** · Mobile filters and keyboard | At 390px, reach **Filters** with Tab and open with Enter. Tab stays inside the dialog. Clear the city and try to apply; native validation keeps the dialog open. Enter a city, select an amenity with Space, and apply. The search summary updates, and focus returns to **Filters**. Reopen and press Escape; the applied selections remain. |
| **RS-115-B2** · Cancellation and focus | At desktop width, open **Request cancellation**. Keyboard focus starts on **Keep booking**. Escape closes the modal and restores focus to the opener. Reopen and choose **Confirm request**. The fixture shows a request, while the provider decision remains a separate step. |
| **RS-115-B3** · Feedback and visual states | Select two feedback choices with the keyboard. The third is disabled and the status announces the limit. Uncheck one and confirm the remaining choice is enabled again. Inspect the loading, empty, and error samples at mobile and desktop widths. |
