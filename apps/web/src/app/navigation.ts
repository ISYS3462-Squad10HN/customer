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

export function followPortalLink(event: LinkActivation, href: string) {
  if (
    event.defaultPrevented ||
    event.button !== 0 ||
    event.altKey ||
    event.ctrlKey ||
    event.metaKey ||
    event.shiftKey
  ) {
    return;
  }
  event.preventDefault();
  navigate(href);
}
