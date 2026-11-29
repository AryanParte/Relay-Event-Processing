import { useState } from 'react';
import type { Detail, History, ReplayCommand, ReplayReceipt } from './api';
import { ApiError, forget, message, query, readSaved, request, save } from './api';
import { usePolling } from './usePolling';
import { Badge, Empty, Heading, LinkId, Pager, Panel, State, Time } from './components';
export default function DeliveryPage({ id }: { id: string }) {
  const [attemptOffset, setAttempt] = useState(0); const [historyOffset, setHistory] = useState(0); const [replayOffset, setReplay] = useState(0);
  const [revision, setRevision] = useState(0);
  const detail = usePolling<Detail>(`/deliveries/${encodeURIComponent(id)}`, revision);
  const history = usePolling<History>(`/deliveries/${encodeURIComponent(id)}/history` + query({ limit: 20, attemptOffset, historyOffset, replayOffset }), revision);
  const key = `replay.${id}`;
  const [pending, setPending] = useState<ReplayCommand | null>(() => readSaved(key));
  const [busy, setBusy] = useState(false); const [notice, setNotice] = useState(''); const [error, setError] = useState('');
  const owner = history.data?.ownership;
  const eligible = !history.error && !detail.error && owner?.status === 'DEAD_LETTER';
  async function replay() {
    if (busy || (!pending && !eligible)) return;
    setBusy(true); setError(''); setNotice('');
    let command = pending;
    try {
      command ??= { deliveryId: id, requestId: crypto.randomUUID(), expectedCycle: owner!.cycle };
      save(key, command); setPending(command);
      const receipt = await request<ReplayReceipt>(`/deliveries/${id}/replays`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ requestId: command.requestId, expectedCycle: command.expectedCycle }) });
      if (receipt.requestId !== command.requestId || receipt.deliveryId !== id) throw new Error('Unexpected replay receipt. Retry the saved request to reconcile.');
      forget(key); setPending(null); setNotice(`Replay accepted for cycle ${receipt.resultingCycle}. Delivery continues asynchronously. Request ${receipt.requestId}.`);
    } catch (cause) {
      setError(message(cause));
      // A definitive conflict did not accept this command. Refresh before offering a new cycle.
      if (cause instanceof ApiError && cause.status === 409) { forget(key); setPending(null); }
    } finally { setBusy(false); setRevision(n => n + 1); }
  }
  return <><Heading title="Delivery details" description="Inspect the frozen request, delivery attempts, and recovery history." /><a className="text-link back-link" href="#deliveries">All deliveries</a><State {...detail} /><State {...history} />
    {detail.data && <Panel title={detail.data.destinationId} description={`Delivery ${id}`}><dl className="facts detail-facts"><div><dt>Current state</dt><dd><Badge value={history.error || detail.error ? 'UNKNOWN' : owner?.status ?? detail.data.status} /></dd></div><div><dt>Event</dt><dd><LinkId kind="event" id={detail.data.eventId} /></dd></div><div><dt>Cycle / reservations</dt><dd>{owner ? `${owner.cycle} / ${owner.attempts_reserved} of ${owner.max_attempts}` : 'Loading…'}</dd></div><div><dt>Cycle deadline</dt><dd><Time value={owner?.cycle_deadline} /></dd></div><div><dt>Next eligible</dt><dd><Time value={owner && ['PENDING', 'RETRY_WAIT'].includes(owner.status) ? owner.next_attempt_at : null} /></dd></div><div><dt>Last outcome / HTTP</dt><dd>{detail.data.lastOutcome ?? 'None'} / {detail.data.lastHttpStatus ?? '—'}</dd></div><div className="wide"><dt>Stable idempotency key</dt><dd className="mono">{detail.data.idempotencyKey}</dd></div><div><dt>Adapter / version</dt><dd>{detail.data.adapterId} / {detail.data.adapterVersion}</dd></div><div><dt>Route / transform versions</dt><dd>{detail.data.routeVersion} / {detail.data.transformVersion}</dd></div><div className="wide"><dt>Current cycle trace ID</dt><dd className="mono">{owner?.trace_id ?? 'Unavailable'}</dd></div></dl>
    <div className="replay-box"><div><h3>Replay this delivery</h3><p>{pending ? `Saved request ${pending.requestId}. Retry it to resolve an uncertain response, even if delivery has progressed.` : eligible ? 'Restore the receiver first. Replay starts a fresh retry budget and preserves the request and idempotency key. Successful siblings stay untouched.' : 'Only dead-lettered deliveries are eligible for a new replay.'}</p></div><button className="primary" disabled={busy || (!pending && !eligible)} onClick={() => void replay()}>{busy ? 'Submitting replay…' : pending ? 'Retry saved replay' : 'Replay delivery'}</button></div>
      {error && <div role="alert" className="error-banner">{error}</div>}{notice && <p role="status" className="success-banner">{notice}</p>}
      <details className="payload"><summary>Frozen outbound request</summary><p>{detail.data.preparedRequest.method} {detail.data.preparedRequest.path} · {detail.data.preparedRequest.contentType}</p><pre>{JSON.stringify({ headers: detail.data.preparedRequest.headers, body: detail.data.preparedRequest.body }, null, 2)}</pre></details>
    </Panel>}
    {history.data && <><Panel title="Attempt history" description="A reservation may end UNKNOWN after a crash. Reservations are not proof of a network send.">{history.data.attempts.length ? <div className="table-scroll" tabIndex={0}><table><thead><tr><th>Cycle / attempt</th><th>Reserved / finished</th><th>Outcome</th><th>Trace / span</th></tr></thead><tbody>{history.data.attempts.map(a => <tr key={a.id}><td>{a.cycle} / {a.ordinal}</td><td><Time value={a.reserved_at} /><span className="subtext"><Time value={a.finished_at} /></span></td><td>{a.outcome ?? 'Unfinished'}<span className="subtext">{a.http_status ? `HTTP ${a.http_status}` : 'No HTTP status'}</span></td><td className="mono trace-id">{a.trace_id ?? '—'}<span className="subtext mono">{a.span_id ?? '—'}</span></td></tr>)}</tbody></table></div> : <Empty>No attempts reserved yet.</Empty>}<Pager offset={attemptOffset} more={history.data.pagination.attemptsHasMore} onChange={setAttempt} label="Attempts" /></Panel>
    <Panel title="Lifecycle history" description="Durable state transitions, oldest first.">{history.data.history.length ? <ol className="timeline">{history.data.history.map(h => <li key={h.id}><div><strong>{h.kind.replaceAll('_', ' ')}</strong><span>Cycle {h.cycle} · {h.status.replaceAll('_', ' ')}</span></div><Time value={h.occurred_at} /></li>)}</ol> : <Empty>No transitions recorded.</Empty>}<Pager offset={historyOffset} more={history.data.pagination.historyHasMore} onChange={setHistory} label="History" /></Panel>
    <Panel title="Replay receipts">{history.data.replays.length ? <div className="table-scroll"><table><thead><tr><th>Request ID</th><th>Cycles</th><th>Accepted</th></tr></thead><tbody>{history.data.replays.map(r => <tr key={r.request_id}><td className="mono">{r.request_id}</td><td>{r.expected_cycle} to {r.resulting_cycle}</td><td><Time value={r.accepted_at} /></td></tr>)}</tbody></table></div> : <Empty>No operator replays for this delivery.</Empty>}<Pager offset={replayOffset} more={history.data.pagination.replaysHasMore} onChange={setReplay} label="Replays" /></Panel></>}
  </>;
}
