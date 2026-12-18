import { useState, useEffect } from 'react';
import type { Room, RoomSelection } from './roomList';
import branches from './fixtures/branches.tsv?raw';
import './roomLocation.css';

type Point = { lat: number; lon: number };
const pins = new Map<string, Point>();
if (
  import.meta.env.DEV &&
  (import.meta.env.DISCOVERY_FIXTURES || import.meta.env.MODE === 'test')
) {
  for (const line of branches.trim().split(/\r?\n/)) {
    const [city, provider, , id, address, lat, lon] = line.split('\t');
    if (
      lat &&
      lon &&
      Math.abs(Number(lat)) <= 85 &&
      Math.abs(Number(lon)) <= 180
    )
      pins.set([city, provider, id, address].join('|'), {
        lat: Number(lat),
        lon: Number(lon),
      });
  }
}

// Web Mercator pixels at the current zoom. Fetch only tiles intersecting this view.
function tiles({ lat, lon }: Point, zoom: number) {
  const size = 2 ** zoom * 256;
  const x = (lon / 360 + 0.5) * size - 256;
  const y =
    (0.5 - Math.asinh(Math.tan((lat * Math.PI) / 180)) / (2 * Math.PI)) * size -
    128;
  const pieces = [];
  for (let col = Math.floor(x / 256); col * 256 < x + 512; col++) {
    for (let row = Math.floor(y / 256); row * 256 < y + 256; row++) {
      pieces.push({
        x: col * 256 - x,
        y: row * 256 - y,
        url:
          'https://tile.openstreetmap.org/' +
          zoom +
          '/' +
          col +
          '/' +
          row +
          '.png',
      });
    }
  }
  return pieces;
}
function PinMap({ point, zoom }: { point: Point; zoom: number }) {
  const pieces = tiles(point, zoom);
  const [loaded, setLoaded] = useState(0);
  const [failed, setFailed] = useState(false);
  const ready = loaded >= pieces.length;
  useEffect(() => {
    if (ready || failed) return;
    const timeout = setTimeout(() => setFailed(true), 10000);
    return () => clearTimeout(timeout);
  }, [ready, failed]);
  if (failed)
    return (
      <div className="pin-message map-error">
        <span role="status">
          Map unavailable. Use the address or open Google Maps.
        </span>
        <button
          type="button"
          className="rs-button"
          onClick={() => {
            setLoaded(0);
            setFailed(false);
          }}
        >
          Retry map
        </button>
      </div>
    );
  return (
    <>
      <svg
        viewBox="0 0 512 256"
        preserveAspectRatio="xMidYMid slice"
        aria-label="Map with a pin at the sample branch"
        role="img"
      >
        {pieces.map((p) => (
          <image
            key={p.url}
            href={p.url}
            x={p.x}
            y={p.y}
            width="256"
            height="256"
            onError={() => setFailed(true)}
            onLoad={() => setLoaded((n) => n + 1)}
          />
        ))}
      </svg>
      {ready ? (
        <span className="stay-pin" aria-hidden="true" />
      ) : (
        <span className="pin-message" role="status">
          Loading map…
        </span>
      )}
      <a
        className="map-credit"
        href="https://www.openstreetmap.org/copyright"
        target="_blank"
        rel="noopener noreferrer"
      >
        © OpenStreetMap contributors
      </a>
    </>
  );
}

export function RoomLocation({
  room,
  selection,
}: {
  room: Room;
  selection: RoomSelection;
}) {
  const address = room.branchAddress?.trim();
  const [message, setMessage] = useState('');
  const [zoom, setZoom] = useState(15);
  if (!address)
    return (
      <section id="room-location">
        <h2>Location</h2>
        <p>
          {selection.criteria.city} · The provider hasn’t shared a street
          address for this room.
        </p>
      </section>
    );
  const point = pins.get(
    [
      selection.criteria.cityCode,
      selection.providerId.toLowerCase(),
      room.branchId?.toLowerCase(),
      address,
    ].join('|'),
  );
  const query = point ? point.lat + ',' + point.lon : address;
  const maps =
    'https://www.google.com/maps/search/?' +
    new URLSearchParams({ api: '1', query });
  async function copy() {
    try {
      await navigator.clipboard.writeText(address!);
      setMessage('Address copied.');
    } catch {
      setMessage(
        'Couldn’t copy. Select the address above to copy it manually.',
      );
    }
  }
  return (
    <section id="room-location" tabIndex={-1} aria-label="Room location">
      <div className="location-info">
        <h2>Location</h2>
        <p className="street-address">{address}</p>
        {point && <p className="sample-location">Demo address and pin</p>}
        <div className="location-actions">
          <a href={maps} target="_blank" rel="noopener noreferrer">
            Open in Google Maps <span aria-hidden="true">↗</span>
          </a>
          <button type="button" onClick={copy}>
            Copy address
          </button>
        </div>
        <span role="status">{message}</span>
      </div>
      {point && (
        <div className="branch-map">
          <PinMap point={point} key={zoom} zoom={zoom} />
          <div className="map-zoom">
            <button
              type="button"
              aria-label="Zoom in"
              disabled={zoom >= 18}
              onClick={() => setZoom(zoom + 1)}
            >
              +
            </button>
            <button
              type="button"
              aria-label="Zoom out"
              disabled={zoom <= 11}
              onClick={() => setZoom(zoom - 1)}
            >
              −
            </button>
          </div>
        </div>
      )}
    </section>
  );
}
