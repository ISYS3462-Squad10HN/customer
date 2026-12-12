/// <reference types="vite/client" />
import { useState } from 'react';
import type { Room } from './roomList';

const demoPhotos = {
  DOUBLE_BED: ['double', 'double-side'],
  SINGLE_TWIN_BED: ['twin'],
  BUNK_BED: ['bunk'],
};

export function roomPhotos(room: Room) {
  if (
    import.meta.env.DEV &&
    import.meta.env.DISCOVERY_FIXTURES &&
    !room.images?.length
  ) {
    return demoPhotos[room.roomType].map(
      (file) => '/src/features/discovery/fixtures/' + file + '.webp',
    );
  }
  return (
    room.images?.filter((url) =>
      url.startsWith('https://cdn.roomscanner.local/rooms/'),
    ) ?? []
  );
}

export function RoomGallery({
  room,
  thumbnail = false,
}: {
  room: Room;
  thumbnail?: boolean;
}) {
  const [index, setIndex] = useState(0);
  const [failed, setFailed] = useState<string[]>([]);
  const photos = roomPhotos(room).filter((url) => !failed.includes(url));
  const active = index % Math.max(photos.length, 1);
  const src = photos[active];
  return (
    <div className="room-gallery">
      <div className="room-photo">
        {src ? (
          <img
            key={src}
            src={src}
            loading={thumbnail ? 'lazy' : 'eager'}
            alt={room.roomName + ' · ' + (active + 1) + ' of ' + photos.length}
            onError={() => setFailed((previous) => [...previous, src])}
          />
        ) : (
          <span>Photo unavailable</span>
        )}
        {src?.startsWith('/src/') && <small>Demo image</small>}
      </div>
      {!thumbnail && photos.length > 1 && (
        <div className="room-photo-controls">
          <button
            aria-label="Previous photo"
            className="rs-button previous-photo"
            type="button"
            onClick={() =>
              setIndex((active + photos.length - 1) % photos.length)
            }
          >
            <span aria-hidden="true" />
          </button>
          <span role="status">
            {active + 1} / {photos.length}
          </span>
          <button
            aria-label="Next photo"
            className="rs-button next-photo"
            type="button"
            onClick={() => setIndex((active + 1) % photos.length)}
          >
            <span aria-hidden="true" />
          </button>
        </div>
      )}
    </div>
  );
}
