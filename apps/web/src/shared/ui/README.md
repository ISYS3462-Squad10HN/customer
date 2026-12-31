# RoomScanner stay theme

Import `stay.css` alongside the base `styles.css` and put `rs-stay` on the page section. Home and Search are examples. Other features can opt in without changing the shell.

- Use DM Sans for controls, prices and body text. Reserve Instrument Serif (`--rs-display`) for headings. Italics highlight the destination.
- Use `--rs-color-ink` on `--rs-page` and the brand colour for actions. Keep error messages in the shared status component.
- Use `rs-button`, `rs-button--primary`, `rs-field` and the shared spacing scale. Keep the focus outline and a 44px minimum target. Use `--rs-radius-control` on controls and `--rs-radius-card` on content.
- Use `--rs-motion-quick` for presses, `--rs-motion-enter` for panels and `--rs-motion-scene` for destination changes. Pair them with `--rs-ease`. Gate decorative motion behind prefers-reduced-motion and keep navigation functional without animation.
- Verify keyboard order, Escape and focus return, long labels, narrow screens and reduced motion before adoption. Keep prices, availability and booking rules in the owning feature.

## RoomScanner graphics

Run `npm run dev` in `apps/web` and open `/examples/graphics/` for the [logo comparison and examples](../../../examples/graphics/). The previous PNG stays in the gallery for comparison.

- Use the [standalone mark or horizontal wordmark](../../../public/brand/) at the original aspect ratio. The suffix describes the background. Use `-light` on white and `-dark` on deep teal. The SVG paths include the lettering and need no font. Use the mark at 16px for the tab and the wordmark at 32px for the header.
- The Home link supplies the accessible name `RoomScanner home`. Leave its image alt empty and keep the visible keyboard outline and 44px minimum target. Forced colors use live text.
- Import `TravelIcon` and `TravelIllustration` from [TravelGraphics](./TravelGraphics.tsx). Icons inherit the text color and use a 24-unit grid with rounded strokes. Choose `stay`, `place`, `luggage`, `sail`, `compass`, `ticket`, `inbox` or `account`. Always provide a text label for the action.
- The static scenes use Home teal, coastal greens and warm sand. They have no behavior or accessible name. The feature supplies the message, live region where appropriate, and recovery action.

```tsx
<button type="button" onClick={openTrips}>
  <TravelIcon name="luggage" /> Trips
</button>
<div role="status">
  <TravelIllustration state="loading" />
  Finding stays…
</div>
```

For `empty`, explain how to change the search. For `error`, describe what failed and offer a safe action. Keep payment recovery with Commerce.

Use [FooterCoast](./FooterCoast.tsx) on dark surfaces. Set a responsive width and automatic height. The [gallery CSS](../../../examples/graphics/gallery.css) moves the boat on hover only inside `prefers-reduced-motion: no-preference`. Keep both transform and transition inside that query so reduced motion leaves the entire scene still.
