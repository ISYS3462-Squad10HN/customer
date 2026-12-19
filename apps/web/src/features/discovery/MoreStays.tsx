import { useState, useEffect } from 'react';
import { followPortalLink } from '../../app/navigation';
import { ProviderPhoto } from './ProviderResults';
import { watchProviderSearch, type ProviderResult } from './providerSearch';
import { providerRoomsHref, type RoomSelection } from './roomList';
import { searchParams, searchHref } from './searchCriteria';
import { roomCurrency } from './RoomStaySummary';
import { filterLabels } from './filterCriteria';

export function MoreStays({ selection }: { selection: RoomSelection }) {
  const { criteria, providerId } = selection;
  const [others, setOthers] = useState<ProviderResult[]>([]);
  const query = searchParams(criteria).toString();
  useEffect(
    () =>
      watchProviderSearch(query, (outcome) => {
        if (outcome.kind !== 'results') return;
        const seen = new Set([providerId.toLowerCase()]);
        setOthers(
          outcome.providers
            .filter((provider) => {
              const id = provider.providerId.toLowerCase();
              if (
                seen.has(id) ||
                !providerRoomsHref(id, criteria) ||
                provider.stockBasis !== 'STAY_AVAILABILITY' ||
                provider.totalAvailableRooms < (criteria.roomQuantity ?? 1)
              )
                return false;
              seen.add(id);
              return true;
            })
            .slice(0, 3),
        );
      }),
    [query, providerId, criteria],
  );
  if (!others.length) return null;
  const all = searchHref(criteria);
  return (
    <section className="more-stays" aria-label="Other places to stay">
      <header>
        <h2>
          More stays in <em>{criteria.city}</em>
        </h2>
        <a href={all} onClick={(e) => followPortalLink(e, all)}>
          See all stays →
        </a>
      </header>
      <div>
        {others.map((provider) => {
          const href = providerRoomsHref(provider.providerId, criteria)!;
          return (
            <a
              key={provider.providerId}
              href={href}
              onClick={(e) => followPortalLink(e, href)}
            >
              <ProviderPhoto
                provider={provider}
                cityCode={criteria.cityCode}
                eager={false}
              />
              <small>{filterLabels[provider.category]}</small>
              <h3>{provider.providerName}</h3>
              <span>
                From{' '}
                <strong>
                  {roomCurrency.format(provider.startingPricePerNight)}
                </strong>{' '}
                per night
              </span>
              <b>View rooms →</b>
            </a>
          );
        })}
      </div>
    </section>
  );
}
