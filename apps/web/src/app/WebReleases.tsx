import './web-releases.css';
import type { webBuild } from './webBuild';

// Public highlights from published web releases only. Keep newest first.
const releases = [
  {
    version: 'v0.0.3',
    date: '2026-12-21',
    title: 'Phone numbers and activation links',
    note: 'Choose a country code when entering a phone number. If your activation link expires, you can request a new one.',
  },
  {
    version: 'v0.0.2',
    date: '2026-12-20',
    title: 'Sign-in and sessions',
    note: 'Signing in now takes you back to the page you wanted to open.',
  },
  {
    version: 'v0.0.1',
    date: '2026-12-19',
    title: 'Customer portal launch',
    note: 'First release of the web app for browsing stays in Japan and South Korea.',
  },
];
const dates = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeZone: 'UTC',
});

export function webLabel(
  build: ReturnType<typeof webBuild> = import.meta.env.WEB_BUILD,
) {
  return build.version
    ? 'Web ' + build.version
    : build.revision
      ? 'Build ' + build.revision
      : 'Local web build';
}

export function WebReleases({
  build = import.meta.env.WEB_BUILD,
}: {
  build?: ReturnType<typeof webBuild>;
}) {
  const { version, date, revision, previous } = build;
  const highlights = releases.filter(
    (entry) => entry.version !== version && (!date || entry.date < date),
  );
  const records =
    version && date
      ? [{ version, date }, ...(previous ?? highlights)]
          .slice(0, 10)
          .map((entry) => ({
            ...entry,
            ...releases.find((item) => item.version === entry.version),
            date: entry.date,
          }))
      : releases;
  return (
    <article className="rs-stay web-releases">
      <header>
        <h1>Release history</h1>
        <p className="web-build">
          {webLabel(build)}
          {version && revision && (
            <>
              {' '}
              · Build <code>{revision}</code>
            </>
          )}
        </p>
      </header>
      <ol aria-label="Web releases">
        {records.map((entry) => (
          <li key={entry.version}>
            <div className="release-meta">
              <strong>{entry.version}</strong>
              <time dateTime={entry.date}>
                {dates.format(new Date(entry.date))}
              </time>
            </div>
            <div>
              <h2>{entry.title ?? 'Web update'}</h2>
              {entry.note && <p>{entry.note}</p>}
            </div>
          </li>
        ))}
      </ol>
    </article>
  );
}
