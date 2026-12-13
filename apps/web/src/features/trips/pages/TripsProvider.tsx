import { createContext, useContext, useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import type { BookingService } from '../services/bookingService';
import { TripsMemory } from '../model/tripsMemory';

const context = createContext<TripsMemory | undefined>(undefined);
/** Keep above the shared App so list/order navigation shares one login's state. */
export function TripsProvider({
  service,
  sessionKey,
  children,
}: {
  service: BookingService;
  sessionKey: string;
  children: ReactNode;
}) {
  const [previous, setPrevious] = useState(
    () => new TripsMemory(service, sessionKey),
  );
  if (previous.service !== service || previous.sessionKey !== sessionKey)
    setPrevious(new TripsMemory(service, sessionKey));
  useEffect(() => () => previous.clear(), [previous]);
  return <context.Provider value={previous}>{children}</context.Provider>;
}
export function useTripsMemory(service: BookingService, sessionKey?: string) {
  const memory = useContext(context);
  return memory?.service === service && memory.sessionKey === sessionKey
    ? memory
    : undefined;
}
