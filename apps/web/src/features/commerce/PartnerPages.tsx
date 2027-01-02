import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { api } from './commerceService';
import { PartnerHistory, PartnerOrder, PartnerStay } from './PartnerStay';
import { PmsHistory } from './PmsHistory';
import { PmsOrderPage } from './PmsOrderPage';
import { PmsQuotePage } from './PmsQuoteForm';
import { canonicalPmsOrderId, partnerPath, returnWarning } from './pmsStay';
import { useOnline } from './session';

type Mode = 'PMS' | 'SIMULATED';

/** Commerce decides whether the PMS or the simulated partner answers. Their orders differ, so the
 * page asks instead of trusting a build setting that could disagree. */
function PartnerMode({
  hasReturned = false,
  children,
}: {
  hasReturned?: boolean;
  children: (mode: Mode) => ReactNode;
}) {
  const { run, busy, error } = useAsyncAction();
  const online = useOnline();
  const [mode, setMode] = useState<Mode>();
  const load = useCallback(
    () =>
      void run(async (signal) => {
        const link = await api<{ mode?: unknown }>(
          partnerPath + '/link',
          signal,
        );
        if (link.mode !== 'PMS' && link.mode !== 'SIMULATED')
          throw new Error('Partner stays are unavailable right now.');
        setMode(link.mode);
      }),
    [run],
  );
  useEffect(() => {
    if (online && !mode) load();
  }, [online, mode, load]);
  if (mode) return children(mode);
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Partner <em>stays</em>
      </h1>
      {busy && <p role="status">Loading partner stays…</p>}
      {!online && (
        <p role="status">
          You’re offline. Partner stays will load when you reconnect.
          {hasReturned && returnWarning}
        </p>
      )}
      {error && (
        <div className="partner-notice">
          <p role="alert">
            {error}
            {hasReturned && returnWarning}
          </p>
          <button
            type="button"
            className="rs-button"
            aria-disabled={busy || !online}
            onClick={() => online && load()}
          >
            Try again
          </button>
        </div>
      )}
    </section>
  );
}

export function PartnerQuotePage({ search }: { search: URLSearchParams }) {
  const earlier = canonicalPmsOrderId(search.get('from'));
  return (
    <PartnerMode>
      {(mode) =>
        mode === 'PMS' ? (
          <PmsQuotePage key={earlier} from={earlier} />
        ) : (
          <PartnerStay />
        )
      }
    </PartnerMode>
  );
}

export function PartnerOrderPage({
  id,
  search,
}: {
  id: string;
  search: URLSearchParams;
}) {
  // Trips admits only UUIDs. Canonicalize its PMS read path, not simulated IDs.
  const pmsId = canonicalPmsOrderId(id);
  if (!pmsId) return null;
  // The registered success URL has a canonical UUID. A pasted case variant must
  // not report a payment return, even when it includes the return query string.
  const hasReturned = id === pmsId && search.get('payment') === 'returned';
  // The raw route key prevents a pasted spelling inheriting a pending return.
  return (
    <PartnerMode hasReturned={hasReturned}>
      {(mode) =>
        mode === 'PMS' ? (
          <PmsOrderPage key={id} id={pmsId} hasReturned={hasReturned} />
        ) : (
          <PartnerOrder key={id} id={id} />
        )
      }
    </PartnerMode>
  );
}

export function PartnerHistoryPage() {
  return (
    <PartnerMode>
      {(mode) => (mode === 'PMS' ? <PmsHistory /> : <PartnerHistory />)}
    </PartnerMode>
  );
}
