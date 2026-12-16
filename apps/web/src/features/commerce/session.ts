import { createContext, useContext, useSyncExternalStore } from 'react';

export type Login = {
  sessionKey: string | null;
  name: string | null;
  customerId: string | null;
  premiumUntil: string | null;
};
export type Account = 'a' | 'b' | 'logout';
export const session = createContext<{
  login: Login;
  refreshSession: () => Promise<void>;
  switchAccount: (account: Account) => void;
  busy: boolean;
  error?: string;
} | null>(null);
export function useCommerce() {
  return useContext(session);
}
function subscribeNetwork(change: () => void) {
  window.addEventListener('online', change);
  window.addEventListener('offline', change);
  return () => {
    window.removeEventListener('online', change);
    window.removeEventListener('offline', change);
  };
}
export function useOnline() {
  return useSyncExternalStore(
    subscribeNetwork,
    () => navigator.onLine,
    () => true,
  );
}
