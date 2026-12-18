/// <reference types="vite/client" />
import { useState } from 'react';
import { useDialog } from '../../shared/headless/useDialog';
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
    room.images?.filter((url) => {
      if (!URL.canParse(url)) return false;
      const image = new URL(url);
      return (
        image.origin === 'https://cdn.roomscanner.local' &&
        !image.username &&
        !image.password &&
        image.pathname.startsWith('/rooms/') &&
        !/%2f|%5c/i.test(image.pathname)
      );
    }) ?? []
  );
}

export function RoomGallery({
  room,
  thumbnail = false,
}: {
  room: Room;
  thumbnail?: boolean;
}) {
  const { dialogProps, titleId, openDialog, closeDialog } = useDialog();
  const [index, setIndex] = useState(0);
  const [failed, setFailed] = useState<string[]>([]);
  const photos = roomPhotos(room).filter((url) => !failed.includes(url));
  const active = index % Math.max(photos.length, 1);
  const src = photos[active];
  const [direction, setDirection] = useState('next');
  function move(step: number) {
    setDirection(step < 0 ? 'previous' : 'next');
    setIndex((active + step + photos.length) % photos.length);
  }
  return (
    <div className="room-gallery" data-direction={direction}>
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
            onClick={() => move(-1)}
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
            onClick={() => move(1)}
          >
            <span aria-hidden="true" />
          </button>
        </div>
      )}
      {!thumbnail && src && (
        <>
          <button
            type="button"
            className="room-expand"
            aria-label="Enlarge photo"
            aria-haspopup="dialog"
            onClick={(event) => openDialog(event.currentTarget)}
          >
            <svg
              width="19"
              height="19"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              aria-hidden="true"
            >
              <path d="M4 10V4h6m4 0h6v6m0 4v6h-6m-4 0H4v-6" />
            </svg>
          </button>
          <dialog
            {...dialogProps}
            className="room-viewer"
            onKeyDown={(event) => {
              if (event.key === 'ArrowLeft') move(-1);
              if (event.key === 'ArrowRight') move(1);
            }}
          >
            <div className="viewer-header">
              <strong id={titleId}>{room.roomName}</strong>
              <button type="button" className="rs-button" onClick={closeDialog}>
                Close
              </button>
            </div>
            <img key={src} src={src} alt={room.roomName} />
            <div className="viewer-footer">
              {photos.length > 1 && (
                <button
                  type="button"
                  className="rs-button"
                  onClick={() => move(-1)}
                >
                  Previous
                </button>
              )}
              <span role="status">
                {active + 1} / {photos.length}
              </span>
              {photos.length > 1 && (
                <button
                  type="button"
                  className="rs-button"
                  onClick={() => move(1)}
                >
                  Next
                </button>
              )}
            </div>
          </dialog>
        </>
      )}
    </div>
  );
}
