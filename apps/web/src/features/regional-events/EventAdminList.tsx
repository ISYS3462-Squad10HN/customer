import { followPortalLink } from '../../app/navigation';
import type { EventWrite } from './eventWrite';
import './event-admin-list.css';

type Row =
  | { eventId: string; isLocked: true }
  | (Pick<EventWrite, 'name' | 'city' | 'country' | 'startDate' | 'endDate'> & {
      eventId: string;
      isLocked: false;
    });

export type AdminListState =
  | { status: 'loading' | 'unavailable' | 'forbidden' }
  | { status: 'ready'; items: readonly Row[] };

const adminLinks = {
  create: '/admin/events/new',
  edit: (id: string) => '/admin/events/' + encodeURIComponent(id) + '/edit',
};

type Props = {
  state: AdminListState;
  retry: () => void;
  links?: typeof adminLinks;
  showHeading?: boolean;
};

export function EventAdminList({
  state,
  retry,
  links = adminLinks,
  showHeading = true,
}: Props) {
  if (state.status === 'loading') return <p role="status">Loading events…</p>;
  if (state.status === 'unavailable') {
    return (
      <div className="rs-stay rs-stay-content event-admin-feedback">
        <p className="rs-status rs-status--error" role="alert">
          Could not load regional events.
        </p>
        <button type="button" className="rs-button" onClick={retry}>
          Retry
        </button>
      </div>
    );
  }
  // A locked entry is a customer response. Do not offer management actions
  // against a partial or stale view of the administrator's catalogue.
  if (
    state.status !== 'ready' ||
    !state.items.every((item) => !item.isLocked)
  ) {
    return (
      <p role="alert">An administrator account is required to manage events.</p>
    );
  }

  return (
    <section
      aria-label={showHeading ? 'Event management' : undefined}
      className="rs-stay rs-stay-content event-admin-list"
    >
      {showHeading && <h1>Manage regional events</h1>}
      <a
        className="rs-button rs-button--primary"
        href={links.create}
        onClick={(e) => followPortalLink(e, links.create)}
      >
        Create event
      </a>
      {state.items.length === 0 ? (
        <p role="status">No regional events yet.</p>
      ) : (
        <ul>
          {state.items.map((item) => {
            const href = links.edit(item.eventId);
            return (
              <li className="rs-stay-panel" key={item.eventId}>
                <div>
                  <strong className="rs-stay-title">{item.name}</strong>
                  <div id={'market-' + item.eventId}>
                    {item.city}, {item.country} ·{' '}
                    <time dateTime={item.startDate}>{item.startDate}</time>
                    {item.startDate !== item.endDate && (
                      <>
                        {' '}
                        to <time dateTime={item.endDate}>{item.endDate}</time>
                      </>
                    )}
                  </div>
                </div>
                <a
                  href={href}
                  className="rs-button"
                  aria-label={'Edit ' + item.name}
                  aria-describedby={'market-' + item.eventId}
                  onClick={(e) => followPortalLink(e, href)}
                >
                  Edit
                </a>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}
