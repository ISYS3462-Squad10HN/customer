import { createRoot } from 'react-dom/client';
import { FooterCoast } from '../../src/shared/ui/FooterCoast';
import {
  TravelIcon,
  TravelIllustration,
} from '../../src/shared/ui/TravelGraphics';

function Samples({ dark = false }: { dark?: boolean }) {
  return (
    <section
      className={dark ? 'night' : ''}
      aria-label={dark ? 'Dark background' : 'Light background'}
    >
      <div className="icons">
        <img
          src={dark ? '/brand/mark-dark.svg' : '/brand/mark-light.svg'}
          width="36"
          height="36"
          alt="RoomScanner"
        />
        {(
          ['stay', 'place', 'luggage', 'sail', 'compass', 'ticket'] as const
        ).map((name) => (
          <TravelIcon key={name} name={name} />
        ))}
      </div>
      <div className="scenes">
        {(['empty', 'loading', 'error'] as const).map((state, i) => (
          <figure key={state}>
            <TravelIllustration state={state} />
            <figcaption>
              {['No stays found', 'Finding stays…', 'Service unavailable'][i]}
            </figcaption>
          </figure>
        ))}
      </div>
    </section>
  );
}
createRoot(document.getElementById('examples')!).render(
  <>
    <Samples />
    <Samples dark />
    <section className="night coast" aria-label="Coastline example">
      <img
        src="/brand/wordmark-dark.svg"
        width="214"
        height="40"
        alt="RoomScanner"
      />
      <FooterCoast />
    </section>
  </>,
);
