/// <reference types="vite/client" />
import { useState } from 'react';
import { useDialog } from '../../shared/headless/useDialog';
import { marketFor, sharedMarketOwner } from './destinations';
import type { Room } from './roomList';

const demoPhotos = {
  DOUBLE_BED: ['double', 'double-side'],
  SINGLE_TWIN_BED: ['twin'],
  BUNK_BED: ['bunk'],
};

type RoomMediaScope = { origin: string; pathPrefix: string };

function readMediaScope(
  raw: string | undefined,
  owner?: string,
): RoomMediaScope | undefined {
  if (!raw) return undefined;
  try {
    const configured: unknown = JSON.parse(raw);
    if (
      !configured ||
      typeof configured !== 'object' ||
      Array.isArray(configured)
    )
      return undefined;
    const scope =
      owner === undefined
        ? configured
        : Object.hasOwn(configured, owner)
          ? (configured as Record<string, unknown>)[owner]
          : undefined;
    if (!scope || typeof scope !== 'object' || Array.isArray(scope))
      return undefined;
    const { origin, pathPrefix } = scope as Record<string, unknown>;
    if (
      typeof origin !== 'string' ||
      !URL.canParse(origin) ||
      typeof pathPrefix !== 'string' ||
      !pathPrefix.startsWith('/') ||
      !pathPrefix.endsWith('/')
    )
      return undefined;
    const parsed = new URL(origin);
    if (parsed.protocol !== 'https:' || origin !== parsed.origin)
      return undefined;
    const path = new URL(pathPrefix, origin);
    if (
      path.origin !== origin ||
      path.pathname !== pathPrefix ||
      path.search ||
      path.hash ||
      /%2f|%5c/i.test(path.pathname)
    )
      return undefined;
    return { origin, pathPrefix };
  } catch {
    return undefined;
  }
}

export function roomPhotos(room: Room, cityCode: string) {
  const market = marketFor(cityCode);
  if (!market) return [];
  const local = market.country === 'JP' || market.country === 'KR';
  const fixtureFlag: unknown = import.meta.env.DISCOVERY_FIXTURES;
  const fixtureMode = fixtureFlag === true || fixtureFlag === 'true';
  if (local && fixtureMode && !room.images?.length) {
    return demoPhotos[room.roomType].map(
      (file) => '/src/features/discovery/fixtures/' + file + '.webp',
    );
  }
  const owner = sharedMarketOwner(market.cityCode);
  const localSetting: string | undefined = import.meta.env
    .VITE_LOCAL_ROOM_MEDIA_SCOPE;
  let scope: RoomMediaScope | undefined;
  if (local) {
    scope =
      localSetting === undefined && fixtureMode
        ? { origin: 'https://cdn.roomscanner.local', pathPrefix: '/rooms/' }
        : readMediaScope(localSetting);
  } else if (owner) {
    scope = readMediaScope(import.meta.env.VITE_PMS_ROOM_MEDIA_ORIGINS, owner);
  }
  if (!scope) return [];
  return (
    room.images?.filter((url) => {
      if (!URL.canParse(url)) return false;
      const image = new URL(url);
      return (
        image.protocol === 'https:' &&
        image.origin === scope.origin &&
        !image.username &&
        !image.password &&
        image.pathname.startsWith(scope.pathPrefix) &&
        !/%2f|%5c/i.test(image.pathname)
      );
    }) ?? []
  );
}

function coverPhoto(room: Room, photos: readonly string[]) {
  const cover = room.images?.[0];
  // A later approved photo stays in the gallery, but is not the room's cover.
  return cover === undefined
    ? photos[0]
    : photos.find((photo) => photo === cover);
}

export function roomCover(room: Room, cityCode: string) {
  return coverPhoto(room, roomPhotos(room, cityCode));
}

export function RoomGallery({
  room,
  cityCode,
  thumbnail = false,
}: {
  room: Room;
  cityCode: string;
  thumbnail?: boolean;
}) {
  const { dialogProps, titleId, openDialog, closeDialog } = useDialog();
  const [index, setIndex] = useState(0);
  const [failed, setFailed] = useState<string[]>([]);
  const photos = roomPhotos(room, cityCode).filter(
    (url) => !failed.includes(url),
  );
  const active = index % Math.max(photos.length, 1);
  const src = thumbnail ? coverPhoto(room, photos) : photos[active];
  const [direction, setDirection] = useState('next');
  if (!src && !thumbnail)
    return <span className="room-photo-unavailable">Photo unavailable</span>;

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
              alt={room.roomName}
              referrerPolicy="no-referrer"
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
