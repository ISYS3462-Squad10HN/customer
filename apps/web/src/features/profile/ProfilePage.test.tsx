// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import type { ApiRequest } from '../../shared/http';
import { ProfilePage } from './ProfilePage';
import type { MembershipLabel } from './ProfilePage';

const saved = {
  customerId: 'c-1',
  email: 'synthetic@example.test',
  phone: { dialCode: '+1', number: '4165550123' },
  countryOfResidence: 'CA',
  birthday: '1999-04-02',
  passportNumber: 'B1234567',
  authMethod: 'LOCAL',
};
const owner = { customerId: 'c-1', isCurrent: () => true };

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

/** Identity that keeps the profile between requests. */
async function open(
  account: object = saved,
  membership: MembershipLabel = 'standard',
) {
  let stored = { ...account };
  const refusals: Response[] = [];
  /** An edit from another device. */
  const elsewhere = (edit: object) => {
    stored = { ...stored, ...edit };
  };
  const request = vi.fn<ApiRequest>(async (_path, options) => {
    const refusal = refusals.shift();
    if (refusal) return refusal;
    if (options.method === 'PATCH')
      stored = { ...stored, ...JSON.parse(options.body as string) };
    return Response.json(stored);
  });
  await act(async () =>
    root.render(
      <ProfilePage request={request} owner={owner} membership={membership} />,
    ),
  );
  return {
    refusals,
    elsewhere,
    patches: () =>
      request.mock.calls.flatMap(([, options]) =>
        options.method === 'PATCH' ? [JSON.parse(options.body as string)] : [],
      ),
  };
}

const field = (name: string) =>
  host.querySelector('form')!.elements.namedItem(name) as HTMLInputElement;
const text = () => host.textContent ?? '';
const facts = () =>
  [...host.querySelectorAll('dl > div')].map((row) => row.textContent);
const flag = () => host.querySelector('.dial-code > img')?.getAttribute('src');
const button = () => host.querySelector('button')!;

async function type(name: string, value: string) {
  await act(async () => {
    field(name).value = value;
    field(name).dispatchEvent(new Event('input', { bubbles: true }));
  });
}
const submit = () =>
  act(async () => host.querySelector('form')!.requestSubmit());

test('CP-PROFILE-S01: shows the saved details, with the flag of the phone number', async () => {
  await open();
  expect(host.querySelector('h1')?.textContent).toBe('Profile');
  expect(facts()).toEqual([
    'Emailsynthetic@example.test',
    'Signs in withPassword',
    'MembershipStandard · See membership',
  ]);
  // Canada shares +1 with 24 other countries. The residence tells which flag to show.
  const code = field('phone.dialCode') as unknown as HTMLSelectElement;
  expect(code.selectedOptions[0]?.text).toBe('Canada (+1)');
  expect(flag()).toBe('/flags/ca.svg');
  expect(field('phone.number').value).toBe('4165550123');
  expect(field('countryOfResidence').value).toBe('CA');
  expect(field('birthday').value).toBe('1999-04-02');
  expect(field('passportNumber').value).toBe('B1234567');
  // Email and password are not part of this form (contract CustomerProfilePatch).
  expect(field('email')).toBeNull();
  expect(host.querySelector('input[type="password"]')).toBeNull();
});

test('a Google account shows how it signs in and no password control', async () => {
  await open({ ...saved, authMethod: 'GOOGLE', passportNumber: null });
  expect(facts()[1]).toBe('Signs in withGoogle');
  expect(field('passportNumber').value).toBe('');
  expect(host.innerHTML).not.toMatch(/type="password"/);
});

test.each<[MembershipLabel, string]>([
  ['premium', 'Premium'],
  ['loading', 'Checking…'],
  ['unavailable', 'Not available right now'],
])('a %s membership reads "%s"', async (membership, label) => {
  await open(saved, membership);
  expect(facts()[2]).toBe(`Membership${label} · See membership`);
  expect(host.querySelector('dl a')?.getAttribute('href')).toBe(
    '/account/premium',
  );
});

test('CP-PROFILE-U01: saves only the edited fields and shows the saved account', async () => {
  const { patches } = await open();
  await type('phone.dialCode', '+84');
  await act(async () =>
    field('phone.dialCode').dispatchEvent(
      new Event('change', { bubbles: true }),
    ),
  );
  expect(flag()).toBe('/flags/vn.svg');
  await type('phone.number', '912 345 678');
  await type('passportNumber', '  ');
  field('phone.number').focus();
  await submit();

  expect(patches()).toEqual([
    { phone: { dialCode: '+84', number: '912345678' }, passportNumber: null },
  ]);
  expect(flag()).toBe('/flags/vn.svg');
  expect(host.querySelector('[role="status"]')?.textContent).toBe(
    'Your changes are saved.',
  );
  expect(button().textContent).toBe('Save changes');
  // Enter saves from inside a field, and the customer stays there.
  expect(document.activeElement).toBe(field('phone.number'));

  await type('birthday', '2000-01-01');
  expect(text()).not.toContain('Your changes are saved.');
});

test('a value saved on another device appears after the next save', async () => {
  const { elsewhere, patches } = await open();
  elsewhere({ phone: { dialCode: '+84', number: '912345678' } });
  await type('birthday', '2000-01-01');
  field('birthday').focus();
  await submit();
  expect(patches()).toEqual([{ birthday: '2000-01-01' }]);
  expect(field('phone.number').value).toBe('912345678');
  expect(flag()).toBe('/flags/vn.svg');
  expect(field('birthday').value).toBe('2000-01-01');
  // The fields are new, so the focus moves to the button and not to the top of the page.
  expect(document.activeElement).toBe(button());
});

test('a refused field shows the reason, keeps the typing and gets the focus', async () => {
  const { refusals } = await open();
  refusals.push(
    Response.json(
      {
        code: 'VALIDATION_FAILED',
        details: [
          {
            field: 'countryOfResidence',
            issue: 'Your account cannot move to this country yet',
          },
        ],
      },
      { status: 400 },
    ),
  );
  await type('countryOfResidence', 'DE');
  await submit();
  const country = field('countryOfResidence');
  expect(country.value).toBe('DE');
  expect(country.getAttribute('aria-invalid')).toBe('true');
  const described = country.getAttribute('aria-describedby')!.split(' ');
  expect(
    described.map((id) => document.getElementById(id)?.textContent),
  ).toContain('Your account cannot move to this country yet');
  expect(document.activeElement).toBe(country);
});

test('a save without an answer keeps the typing and offers another try', async () => {
  const { refusals, patches } = await open();
  refusals.push(new Response(null, { status: 504 }));
  await type('phone.number', '4165550199');
  await submit();
  expect(host.querySelector('[role="alert"]')?.textContent).toContain(
    'could not confirm that your changes were saved',
  );
  expect(field('phone.number').value).toBe('4165550199');
  await submit();
  expect(host.querySelector('[role="alert"]')).toBeNull();
  expect(text()).toContain('Your changes are saved.');
  expect(patches()).toHaveLength(2);
});

test('shows a loading state, then an error with a way to try again', async () => {
  const answers: ((response: Response) => void)[] = [];
  const request = vi.fn<ApiRequest>(
    () => new Promise((resolve) => answers.push(resolve)),
  );
  await act(async () =>
    root.render(
      <StrictMode>
        <ProfilePage request={request} owner={owner} membership="standard" />
      </StrictMode>,
    ),
  );
  expect(host.querySelector('[role="status"]')?.textContent).toBe(
    'Loading your profile…',
  );
  await act(async () => answers.at(-1)!(new Response(null, { status: 503 })));
  expect(host.querySelector('[role="alert"]')?.textContent).toContain(
    'We couldn’t load your profile.',
  );
  expect(host.querySelector('form')).toBeNull();

  await act(async () => button().click());
  // The button is gone, so the focus moves to the heading and not to the top of the page.
  expect(document.activeElement).toBe(host.querySelector('h1'));
  await act(async () => answers.at(-1)!(Response.json(saved)));
  expect(field('phone.number').value).toBe('4165550123');
});

test('says that the page is unavailable while Identity has it switched off', async () => {
  const request = async () => new Response(null, { status: 404 });
  await act(async () =>
    root.render(
      <ProfilePage request={request} owner={owner} membership="standard" />,
    ),
  );
  expect(text()).toContain('This page is currently unavailable.');
  expect(host.querySelector('a')?.getAttribute('href')).toBe('/account');
  expect(host.querySelector('[role="alert"]')).toBeNull();
});
