import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import {
  browserHref,
  followPortalLink,
  navigate,
  skipToContent,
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

test('skipping to main preserves activation data and the history entry', () => {
  const main = { focus: vi.fn(), scrollIntoView: vi.fn() };
  const getElementById = vi.fn(() => main);
  vi.stubGlobal('document', { getElementById });
  Object.assign(location, { pathname: '/activate', hash: '#token=fixture' });
  const event = linkEvent();
  skipToContent(event);
  expect(getElementById).toHaveBeenCalledWith('portal-content');
  expect(event.preventDefault).toHaveBeenCalledOnce();
  expect(main.focus).toHaveBeenCalledOnce();
  expect(main.scrollIntoView).toHaveBeenCalledOnce();
  expect(browserHref()).toBe('/activate#token=fixture');
  expect(pushState).not.toHaveBeenCalled();
  expect(replaceState).not.toHaveBeenCalled();
});

test('keeps the native anchor fallback when main is missing', () => {
  vi.stubGlobal('document', { getElementById: () => null });
  const event = linkEvent();
  skipToContent(event);
  expect(event.preventDefault).not.toHaveBeenCalled();
});

test('handles ordinary anchor activation as in-app navigation', () => {
  const event = linkEvent();
  followPortalLink(event, '/search');
  expect(event.preventDefault).toHaveBeenCalledOnce();
  expect(pushState).toHaveBeenCalledWith(null, '', '/search');
});

test('footer Search clears the query and returns focus without replacing the previous search', () => {
  const main = { focus: vi.fn(), scrollIntoView: vi.fn() };
  vi.stubGlobal('document', { getElementById: () => main });
  Object.assign(location, { pathname: '/search', search: '?cityCode=KR-SEL' });
  const event = linkEvent();
  followPortalLink(event, '/search');
  expect(event.preventDefault).toHaveBeenCalledOnce();
  expect(pushState).toHaveBeenCalledExactlyOnceWith(null, '', '/search');
  expect(replaceState).not.toHaveBeenCalled();
  expect(main.focus).toHaveBeenCalledWith({ preventScroll: true });
  expect(main.scrollIntoView).toHaveBeenCalledWith({ block: 'start' });
});

test('search filters keep their own focus when only the query changes', () => {
  Object.assign(location, { pathname: '/search', search: '?cityCode=KR-SEL' });
  const getElementById = vi.fn();
  vi.stubGlobal('document', { getElementById });
  followPortalLink(linkEvent(), '/search?cityCode=JP-TYO');
  expect(getElementById).not.toHaveBeenCalled();
  expect(pushState).toHaveBeenCalledOnce();
});

test('a current-page footer link returns focus to content without adding history', () => {
  location.pathname = '/search';
  const main = { focus: vi.fn(), scrollIntoView: vi.fn() };
  vi.stubGlobal('document', { getElementById: () => main });
  const event = linkEvent();
  followPortalLink(event, '/search');
  expect(event.preventDefault).toHaveBeenCalledOnce();
  expect(main.focus).toHaveBeenCalledWith({ preventScroll: true });
  expect(main.scrollIntoView).toHaveBeenCalledWith({ block: 'start' });
  expect(pushState).not.toHaveBeenCalled();
  expect(replaceState).not.toHaveBeenCalled();
});

test('the Home link focuses main and scrolls to the top when Home is already open', () => {
  const scrollTo = vi.fn();
  const focus = vi.fn();
  vi.stubGlobal('document', { getElementById: () => ({ focus }) });
  vi.stubGlobal('window', {
    history: { pushState, replaceState },
    location,
    scrollTo,
  });
  const event = linkEvent();
  followPortalLink(event, '/');
  expect(event.preventDefault).toHaveBeenCalledOnce();
  expect(focus).toHaveBeenCalledExactlyOnceWith({ preventScroll: true });
  expect(scrollTo).toHaveBeenCalledExactlyOnceWith({
    top: 0,
    behavior: 'instant',
  });
  expect(pushState).not.toHaveBeenCalled();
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
  skipToContent(event);
  followPortalLink(event, '/trips');
  expect(event.preventDefault).not.toHaveBeenCalled();
  expect(pushState).not.toHaveBeenCalled();
});
