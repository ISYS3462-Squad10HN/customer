import { useState } from 'react';
import { marketFor, type Destination } from './destinations';
import { roomTypes } from './searchCriteria';
import { filterLabels } from './filterCriteria';
import './ideas.css';

const escapes = [
  {
    label: 'By the sea',
    code: 'KR-CJU',
    photo: 'destinations/jeju-640',
    title: 'Island days in Jeju',
    description:
      'Follow the coastline from black-rock beaches to quiet fishing villages.',
  },
  {
    label: 'Mountain walks',
    code: 'JP-KYO',
    photo: 'destinations/kyoto-640',
    title: 'Kyoto beyond the temples',
    description:
      'Start in the old streets and spend an afternoon on the trails of Higashiyama.',
  },
  {
    label: 'City nights',
    code: 'JP-TYO',
    photo: 'destinations/tokyo-640',
    title: 'Tokyo after sunset',
    description:
      'Take the evening train to Shinjuku for neon streets and late-night ramen.',
  },
  {
    label: 'Riverside',
    code: 'KR-SEL',
    photo: 'home/seoul-1280',
    title: 'A slower side of Seoul',
    description:
      'Spend the day between neighbourhood cafés and a sunset walk along the Han River.',
  },
].filter((idea) => marketFor(idea.code));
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
  const market = marketFor(selected) ?? marketFor('JP-TYO')!;
  return (
    <div className="stay-ideas">
      <section aria-label="Trip inspiration">
        <div className="idea-heading">
          <h2>Plan a getaway</h2>
          <div className="idea-tabs">
            {escapes.map((item) => (
              <button
                key={item.code}
                type="button"
                aria-pressed={idea === item}
                onClick={() => setIdea(item)}
              >
                {item.label}
              </button>
            ))}
          </div>
        </div>
        <div className="idea-scene" key={idea.code}>
          <img
            alt=""
            loading="lazy"
            src={'/discovery/' + idea.photo + '.webp'}
          />
          <div aria-live="polite">
            <h3>{idea.title}</h3>
            <p>{idea.description}</p>
            <button
              type="button"
              className="rs-button"
              onClick={() => choose(marketFor(idea.code)!)}
            >
              Explore {marketFor(idea.code)!.city}{' '}
              <span aria-hidden="true">↗</span>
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
