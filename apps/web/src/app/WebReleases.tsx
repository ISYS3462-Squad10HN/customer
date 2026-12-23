import type { webBuild } from './webBuild';

// Public highlights from published web releases only. Keep newest first.
const releases = [
  {
    version: 'v0.0.3',
    date: '2026-12-21',
    note: 'Choose a country code when entering a phone number. If your activation link expires, you can request a new one.',
  },
  {
    version: 'v0.0.2',
    date: '2026-12-20',
    note: 'Signing in now takes you back to the page you wanted to open.',
  },
  {
    version: 'v0.0.1',
    date: '2026-12-19',
    note: 'First release of the RoomScanner customer portal.',
  },
];
const dates = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeZone: 'UTC',
});

export function WebReleases({
  build = import.meta.env.WEB_BUILD,
}: {
  build?: ReturnType<typeof webBuild>;
}) {
  const { version, date, revision, previous } = build;
  const highlights = releases.filter(
    (entry) => entry.version !== version && (!date || entry.date <= date),
  );
  const records =
    version && date
      ? [{ version, date }, ...(previous?.length ? previous : highlights)]
          .slice(0, 10)
          .map((entry) => ({
            ...entry,
            note: releases.find((item) => item.version === entry.version)?.note,
          }))
      : releases;
  return (
    <details className="web-releases">
      <summary>
        {version
          ? 'Web ' + version
          : revision
            ? 'Web preview · ' + revision
            : 'Local web build'}{' '}
        <span>Release history</span>
      </summary>
      {version && <p>Web build {revision}</p>}
      <ol aria-label="Web releases">
        {records.map((entry) => (
          <li key={entry.version}>
            <strong>{entry.version}</strong>
            <time dateTime={entry.date}>
              {dates.format(new Date(entry.date))}
            </time>
            {entry.note && <p>{entry.note}</p>}
          </li>
        ))}
      </ol>
    </details>
  );
}
