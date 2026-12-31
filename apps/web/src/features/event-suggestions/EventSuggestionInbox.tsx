import type { MouseEvent } from 'react';
import { EmptyState } from '../../shared/ui/StateView';
import './event-suggestions.css';

const providerTypes = {
  HOTEL: 'Hotel',
  RESORT: 'Resort',
  MOTEL_HOSTEL: 'Motel or hostel',
  HOMESTAY: 'Homestay',
} as const;

type SuggestedProvider = {
  providerId: string;
  accommodationProviderName: string;
  name: string;
  type: keyof typeof providerTypes;
  logoUrl?: string | null;
  pricePerNight: number;
  overallRating: number | null;
};

// Browser notification fields used by this view. Event details are optional in the shared inbox schema.
export type InboxNotification = {
  createdAt?: string;
  notificationId: string;
  bookingId?: string | null;
  read?: boolean;
  type: string;
  event?: {
    name?: string;
    city?: string;
    country?: string;
    cityCode?: string;
    startDate?: string;
  } | null;
  topProviders?: readonly SuggestedProvider[];
};

type EventSuggestion = {
  eventName: string;
  read?: boolean;
  location: string;
  startDate?: string;
  searchHref: string;
  providers: InboxNotification['topProviders'];
};

const usd = new Intl.NumberFormat('en-US', {
  style: 'currency',
  currency: 'USD',
  currencyDisplay: 'code',
});

function partnerLogo(value: string | null | undefined) {
  return value?.startsWith('https://') && URL.canParse(value)
    ? value
    : undefined;
}

export function EventSuggestionInbox({
  notifications,
  onSearch,
}: {
  notifications: readonly InboxNotification[];
  onSearch?: (event: MouseEvent<HTMLAnchorElement>, href: string) => void;
}) {
  // Use the current signed-in inbox snapshot. Replayed or overlapping pages may contain the same ID.
  const suggestions = new Map<string, EventSuggestion>();
  for (const {
    notificationId,
    type,
    event,
    topProviders,
    read,
  } of notifications) {
    if (type !== 'EVENT_ROOMS_SUGGESTED' || suggestions.has(notificationId)) {
      continue;
    }
    if (
      !event?.name ||
      !event.city ||
      !event.country ||
      !event.cityCode ||
      !/^[A-Z]{2}-[A-Z]{3}$/.test(event.cityCode) ||
      !event.cityCode.startsWith(event.country + '-')
    ) {
      continue;
    }

    const query = new URLSearchParams({
      city: event.city,
      country: event.country,
      cityCode: event.cityCode,
    });
    suggestions.set(notificationId, {
      eventName: event.name,
      read,
      location: event.city + ', ' + event.country,
      startDate: event.startDate,
      searchHref: '/search?' + query,
      providers: topProviders,
    });
  }

  return (
    <section
      className="rs-stay rs-stay-content event-suggestions"
      aria-label="Event suggestions"
    >
      <h2 className="rs-stay-title">Event suggestions</h2>
      {suggestions.size === 0 ? (
        <EmptyState
          title="No event suggestions yet."
          action={
            <a
              className="rs-button rs-button--primary"
              href="/search"
              onClick={(event) => onSearch?.(event, '/search')}
            >
              Find a room
            </a>
          }
        >
          Suggestions appear when an event matches your interests.
        </EmptyState>
      ) : (
        <ul className="event-suggestions__list">
          {[...suggestions].map(([id, item]) => (
            <li key={id}>
              <article className="rs-stay-panel event-suggestions__item">
                <h3 className="rs-stay-title">{item.eventName}</h3>
                {item.read === false && <strong>Unread</strong>}
                <p>{item.location}</p>
                {item.startDate && (
                  <p>
                    Starts{' '}
                    <time dateTime={item.startDate}>{item.startDate}</time>
                  </p>
                )}
                {!item.providers?.length ? (
                  <p className="event-suggestions__empty">
                    {item.providers === undefined
                      ? 'This notification did not include recommendations.'
                      : 'No providers were available for these event dates.'}
                  </p>
                ) : (
                  <ul className="event-suggestions__providers">
                    {item.providers.map((provider) => {
                      const logo = partnerLogo(provider.logoUrl);
                      return (
                        <li key={provider.providerId}>
                          {logo && (
                            <img
                              src={logo}
                              alt=""
                              width={40}
                              height={40}
                              loading="lazy"
                              referrerPolicy="no-referrer"
                            />
                          )}
                          <h4>{provider.name}</h4>
                          <p>
                            {provider.accommodationProviderName} ·{' '}
                            {providerTypes[provider.type]}
                          </p>
                          <p className="event-suggestions__price">
                            {usd.format(provider.pricePerNight)} per night
                          </p>
                          {provider.overallRating !== null && (
                            <p>
                              Overall rating {provider.overallRating} out of 5
                            </p>
                          )}
                        </li>
                      );
                    })}
                  </ul>
                )}
                <a
                  className="rs-button rs-button--primary event-suggestions__search"
                  href={item.searchHref}
                  onClick={(event) => onSearch?.(event, item.searchHref)}
                >
                  Search all accommodation in {item.location}
                </a>
              </article>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
