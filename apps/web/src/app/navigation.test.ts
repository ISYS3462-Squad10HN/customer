import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import {
  browserHref,
  followPortalLink,
  navigate,
  subscribeToNavigation,
} from './navigation';

const pushState = vi.fn();
const replaceState = vi.fn();
const events = new EventTarget();
const location = { pathname: '/', search: '', hash: '' };

beforeEach(() => {
  vi.clearAllMocks();
  Object.assign(location, { pathname: '/', search: '', hash: '' });
  vi.stubGlobal(
    'window',
    Object.assign(events, { history: { pushState, replaceState }, location }),
  );
});

afterEach(() => vi.unstubAllGlobals());

test('writes native browser history and notifies navigation subscribers', () => {
  const update = vi.fn();
  const unsubscribe = subscribeToNavigation(update);
  expect(browserHref()).toBe('/');
  navigate('/search?city=Seoul');
  expect(pushState).toHaveBeenCalledWith(null, '', '/search?city=Seoul');
  expect(update).toHaveBeenCalledTimes(1);
  navigate('/account', true);
  expect(replaceState).toHaveBeenCalledWith(null, '', '/account');
  events.dispatchEvent(new Event('popstate'));
  expect(update).toHaveBeenCalledTimes(3);
  unsubscribe();
  events.dispatchEvent(new Event('popstate'));
  navigate('/inbox');
  expect(update).toHaveBeenCalledTimes(3);
});

test('does not append history for the current or an external URL', () => {
  navigate('/');
  navigate('//other.example/search');
  navigate('/..//other.example/search');
  expect(pushState).not.toHaveBeenCalled();
});

function linkEvent() {
  return {
    button: 0,
    defaultPrevented: false,
    altKey: false,
    ctrlKey: false,
    metaKey: false,
    shiftKey: false,
    preventDefault: vi.fn(),
  };
}

test('handles ordinary anchor activation as in-app navigation', () => {
  const event = linkEvent();
  followPortalLink(event, '/search');
  expect(event.preventDefault).toHaveBeenCalledOnce();
  expect(pushState).toHaveBeenCalledWith(null, '', '/search');
});

test.each([
  { defaultPrevented: true },
  { button: 1 },
  { altKey: true },
  { ctrlKey: true },
  { metaKey: true },
  { shiftKey: true },
])('preserves native link behavior for %o', (modifiers) => {
  const event = { ...linkEvent(), ...modifiers };
  followPortalLink(event, '/trips');
  expect(event.preventDefault).not.toHaveBeenCalled();
  expect(pushState).not.toHaveBeenCalled();
});
