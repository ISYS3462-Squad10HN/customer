import { useState } from 'react';
import { homeCities, marketFor, type Destination } from './destinations';
import { destinationPhoto } from './destinationPhotos';
import { roomTypes } from './searchCriteria';
import { filterLabels } from './filterCriteria';
import './ideas.css';

const cityIdeas: Readonly<
  Partial<Record<string, { title: string; description: string }>>
> = {
  'JP-TYO': {
    title: 'Tokyo after sunset',
    description:
      'Watch the lights come on around Tokyo Tower as the city slips into evening.',
  },
  'KR-SEL': {
    title: 'An evening at Gyeongbokgung',
    description: 'See Gyeonghoeru Pavilion reflected in the palace pond.',
  },
  'VN-HAN': {
    title: 'Lakeside in Hanoi',
    description:
      'Take a walk around Hoan Kiem Lake and look for the red Huc Bridge.',
  },
  'TH-BKK': {
    title: 'Bangkok by the river',
    description: 'Look across the Chao Phraya to see Wat Arun from the water.',
  },
  'FR-PAR': {
    title: 'Paris at dusk',
    description: 'See the Eiffel Tower light up from Les Invalides.',
  },
  'DE-BER': {
    title: 'Berlin on the Spree',
    description:
      'Follow the river past Berlin Cathedral and through the city centre.',
  },
};
const escapes = homeCities.flatMap((market) => {
  const copy = cityIdeas[market.cityCode];
  const photo = destinationPhoto(market.cityCode);
  return copy && photo ? [{ market, photo, ...copy }] : [];
});
type Type = (typeof roomTypes)[number];
function RoomSketch({ type }: { type: Type }) {
  const twin = type === 'SINGLE_TWIN_BED';
  const bunk = type === 'BUNK_BED';
  return (
    <svg
      viewBox="0 0 170 96"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <path d="M4 87h162M12 87V16h146v71M23 16V5h124v11" opacity=".28" />
      <path d="M29 16v15m-7 10 4-10h6l4 10zM141 16v15m-7 10 4-10h6l4 10z" />
      {bunk ? (
        <>
          <path d="M41 87V21h88v66M41 45h88M41 76h88M41 37h88M41 68h88M104 37v49m16-49v49M104 49h16m-16 11h16m-16 12h16M47 37v-7h23v7m-23 31v-7h23v7" />
        </>
      ) : (
        <>
          <path d="M70 42V22h30v20zM74 38l8-8 5 5 4-3 5 6" />
          {(twin ? [25, 93] : [32]).map((x) => (
            <g key={x} transform={'translate(' + x + ',0)'}>
              <rect x="0" y="49" width={twin ? 52 : 106} height="31" rx="3" />
              <rect x="7" y="55" width={twin ? 38 : 43} height="12" rx="4" />
              {!twin && <rect x="56" y="55" width="43" height="12" rx="4" />}
              <rect
                x="-3"
                y="66"
                width={twin ? 58 : 112}
                height="14"
                rx="3"
                fill="var(--paper)"
              />
              <path d={'M1 80v7m' + (twin ? 50 : 104) + ' 0v-7'} />
            </g>
          ))}
        </>
      )}
    </svg>
  );
}
export function StayIdeas({
  selected,
  choose,
}: {
  selected: string;
  choose: (market: Destination, type?: Type) => void;
}) {
  const [idea, setIdea] = useState(escapes[0]!);
  const market = marketFor(selected) ?? idea.market;
  return (
    <div className="stay-ideas">
      <section aria-label="Trip inspiration">
        <div className="idea-heading">
          <h2>Plan a getaway</h2>
          <div className="idea-tabs">
            {escapes.map((item) => (
              <button
                key={item.market.cityCode}
                type="button"
                aria-pressed={idea === item}
                onClick={() => setIdea(item)}
              >
                {item.market.city}
              </button>
            ))}
          </div>
        </div>
        <div className="idea-scene" key={idea.market.cityCode}>
          <img alt="" loading="lazy" src={idea.photo + '-640.webp'} />
          <div aria-live="polite">
            <h3>{idea.title}</h3>
            <p>{idea.description}</p>
            <button
              type="button"
              className="rs-button"
              onClick={() => choose(idea.market)}
            >
              Explore {idea.market.city} <span aria-hidden="true">↗</span>
            </button>
          </div>
        </div>
      </section>
      <section aria-label="Room suggestions">
        <div className="idea-heading">
          <h2>Find your room</h2>
          <span>
            Search in <strong>{market.city}</strong>
          </span>
        </div>
        <div className="room-ideas">
          {[roomTypes[2], roomTypes[1], roomTypes[0]].map((type) => (
            <button
              type="button"
              key={type}
              onClick={() => choose(market, type)}
            >
              <RoomSketch type={type} />
              <span>{filterLabels[type]}</span>
              <span className="city-arrow" aria-hidden="true" />
            </button>
          ))}
        </div>
      </section>
    </div>
  );
}
