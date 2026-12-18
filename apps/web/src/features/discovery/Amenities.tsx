import { filterLabels } from './filterCriteria';
import type { amenities } from './searchCriteria';

export function Amenities({
  items,
}: {
  items?: readonly (typeof amenities)[number][];
}) {
  if (!items?.length) return null;
  return (
    <ul className="stay-amenities" aria-label="Amenities">
      {items.map((item) => (
        <li key={item} data-amenity={item}>
          {filterLabels[item]}
        </li>
      ))}
    </ul>
  );
}
