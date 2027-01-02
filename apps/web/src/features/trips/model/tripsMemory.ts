import {
  bookingGroups,
  type BookingGroup,
  type BookingPage,
} from './booking.types';
import type { BookingService } from '../services/bookingService';

export type SavedTrips = { page: BookingPage; seen: string[] };
/** Private, in-memory navigation state for one login. Never an authorization source. */
export class TripsMemory {
  group: BookingGroup = 'PENDING_AND_ACTIVE';
  returnTo: string | null = null;
  refused = false;
  private pages = new Map<BookingGroup, SavedTrips>();
  private revisions = new Map<BookingGroup, number>();
  constructor(
    readonly service: BookingService,
    readonly sessionKey: string,
  ) {}
  selectGroup(group: BookingGroup) {
    this.group = group;
    this.returnTo = null;
  }
  rememberOpener(id: string) {
    this.returnTo = id;
  }
  forgetOpener() {
    this.returnTo = null;
  }
  read(group: BookingGroup): SavedTrips | undefined {
    const saved = this.pages.get(group);
    return saved
      ? {
          page: { ...saved.page, items: [...saved.page.items] },
          seen: [...saved.seen],
        }
      : undefined;
  }
  write(group: BookingGroup, page: BookingPage, seen: string[]) {
    if (!this.refused)
      this.pages.set(group, {
        page: { ...page, items: [...page.items] },
        seen: [...seen],
      });
  }
  revision(group: BookingGroup) {
    return this.revisions.get(group) ?? 0;
  }
  forget(group: BookingGroup) {
    this.pages.delete(group);
    this.revisions.set(group, this.revision(group) + 1);
  }
  clear() {
    bookingGroups.forEach((group) => this.forget(group));
    this.group = 'PENDING_AND_ACTIVE';
    this.returnTo = null;
  }
  refuse() {
    this.clear();
    this.refused = true;
  }
}
