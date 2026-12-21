// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { ResendActivation } from './ResendActivation';
import { createResendFlow } from './registrationFlow';

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const input = () => host.querySelector('input')!;

async function submit(email: string) {
  await act(async () => {
    Object.getOwnPropertyDescriptor(
      HTMLInputElement.prototype,
      'value',
    )!.set!.call(input(), email);
    input().dispatchEvent(new Event('input', { bubbles: true }));
  });
  await act(async () =>
    host
      .querySelector('form')!
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })),
  );
}

test('CP-REG-S03: corrects the email, then confirms without revealing an account', async () => {
  const resendActivation = vi.fn(async () => ({ kind: 'accepted' as const }));
  const flow = createResendFlow({ resendActivation });
  await act(async () => root.render(<ResendActivation flow={flow} />));

  await submit('wrong');
  expect(resendActivation).not.toHaveBeenCalled();
  expect(input().getAttribute('aria-invalid')).toBe('true');
  expect(document.activeElement).toBe(input());

  await submit('synthetic_user@example.com');
  expect(resendActivation).toHaveBeenCalledWith('synthetic_user@example.com');
  expect(input().hasAttribute('aria-invalid')).toBe(false);
  expect(host.querySelector('[role=status]')?.textContent).toMatch(
    /^If synthetic_user@example.com has an account that needs activation/,
  );
});
