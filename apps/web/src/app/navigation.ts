import type { MouseEvent } from 'react';
import { readPortalUrl } from './routes';

const navigationEvent = 'roomscanner:navigate';

export function browserHref() {
  return (
    window.location.pathname + window.location.search + window.location.hash
  );
}

export function subscribeToNavigation(subscriber: () => void) {
  window.addEventListener('popstate', subscriber);
  window.addEventListener(navigationEvent, subscriber);
  return () => {
    window.removeEventListener('popstate', subscriber);
    window.removeEventListener(navigationEvent, subscriber);
  };
}

export function navigate(href: string, replace = false) {
  const url = readPortalUrl(href);
  if (!url) return;
  const destination = url.pathname + url.search + url.hash;
  if (destination === browserHref()) return;
  if (replace) {
    window.history.replaceState(null, '', destination);
  } else {
    window.history.pushState(null, '', destination);
  }
  window.dispatchEvent(new Event(navigationEvent));
}

type LinkActivation = Pick<
  MouseEvent,
  | 'button'
  | 'defaultPrevented'
  | 'altKey'
  | 'ctrlKey'
  | 'metaKey'
  | 'shiftKey'
  | 'preventDefault'
>;

function isPlainActivation(event: LinkActivation) {
  return (
    !event.defaultPrevented &&
    event.button === 0 &&
    !event.altKey &&
    !event.ctrlKey &&
    !event.metaKey &&
    !event.shiftKey
  );
}

export function skipToContent(event: LinkActivation) {
  if (!isPlainActivation(event)) return;
  const main = document.getElementById('portal-content');
  if (!main) return;
  // Native anchor navigation would replace a page's fragment, including an activation token.
  event.preventDefault();
  focusContent(main);
}

function focusContent(main: HTMLElement) {
  main.focus({ preventScroll: true });
  main.scrollIntoView({ block: 'start' });
}

export function followPortalLink(event: LinkActivation, href: string) {
  if (!isPlainActivation(event)) return;
  if (href === '/' && browserHref() === '/') {
    event.preventDefault();
    document.getElementById('portal-content')?.focus({ preventScroll: true });
    window.scrollTo({ top: 0, behavior: 'instant' });
    return;
  }
  // A footer link to the current page doesn't trigger a route change.
  if (href === browserHref()) return skipToContent(event);
  // Clearing the search query does not trigger the shell's pathname effect.
  const resetsPage = href === window.location.pathname;
  event.preventDefault();
  navigate(href);
  if (resetsPage) {
    const main = document.getElementById('portal-content');
    if (main) focusContent(main);
  }
}
