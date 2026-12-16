/// <reference types="vite/client" />
import { useState } from 'react';
import { useDialog } from '../../shared/headless/useDialog';
import type { Room } from './roomList';

const demoPhotos = {
  DOUBLE_BED: ['double', 'double-side'],
  SINGLE_TWIN_BED: ['twin'],
  BUNK_BED: ['bunk'],
};

function approvedPhoto(room: Room, image: string) {
  if (!room.sourceSquadId)
    return image.startsWith('https://cdn.roomscanner.local/rooms/');
  if (room.sourceSquadId !== 'SQUAD-9' || room.stockBasis !== 'CATALOGUE')
    return false;
  try {
    const url = new URL(image);
    const origins = import.meta.env.VITE_PMS_SQUAD_9_IMAGE_ORIGINS ?? '';
    return (
      url.protocol === 'https:' &&
      !url.username &&
      !url.password &&
      origins.split(',').some((origin: string) => origin.trim() === url.origin)
    );
  } catch {
    return false;
  }
}

export function roomPhotos(room: Room) {
  if (
    import.meta.env.DEV &&
    import.meta.env.DISCOVERY_FIXTURES &&
    !room.sourceSquadId &&
    !room.images?.length
  ) {
    return demoPhotos[room.roomType].map(
      (file) => '/src/features/discovery/fixtures/' + file + '.webp',
    );
  }
  return room.images?.filter((url) => approvedPhoto(room, url)) ?? [];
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
            referrerPolicy="no-referrer"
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
            <img
              key={src}
              src={src}
              referrerPolicy="no-referrer"
              alt={room.roomName}
            />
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
