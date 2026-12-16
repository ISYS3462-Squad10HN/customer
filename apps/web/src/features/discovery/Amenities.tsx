import { filterLabels } from './filterCriteria';
import type { ListingAmenity } from './searchCriteria';

const labels: Record<ListingAmenity, string> = {
  ...filterLabels,
  AIR_CONDITIONING: 'Air conditioning',
  PRIVATE_BATHROOM: 'Private bathroom',
  DISABLED_FACILITIES: 'Accessible facilities',
};

export function Amenities({ items }: { items?: readonly ListingAmenity[] }) {
  if (!items?.length) return null;
  return (
    <ul className="stay-amenities" aria-label="Amenities">
      {items.map((item) => (
        <li key={item} data-amenity={item}>
          {labels[item]}
        </li>
      ))}
    </ul>
  );
}
