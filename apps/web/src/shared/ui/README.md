# RoomScanner stay theme

Import `stay.css` alongside the base `styles.css` and put `rs-stay` on the page section. Home and Search are examples. Other features can opt in without changing the shell.

- Use DM Sans for controls, prices and body text. Reserve Instrument Serif (`--rs-display`) for headings. Italics highlight the destination.
- Use `--rs-color-ink` on `--rs-page` and the brand colour for actions. Keep error messages in the shared status component.
- Use `rs-button`, `rs-button--primary`, `rs-field` and the shared spacing scale. Keep the focus outline and a 44px minimum target. Use `--rs-radius-control` on controls and `--rs-radius-card` on content.
- Use `--rs-motion-quick` for presses, `--rs-motion-enter` for panels and `--rs-motion-scene` for destination changes. Pair them with `--rs-ease`. Gate decorative motion behind prefers-reduced-motion and keep navigation functional without animation.
- Verify keyboard order, Escape and focus return, long labels, narrow screens and reduced motion before adoption. Keep prices, availability and booking rules in the owning feature.
