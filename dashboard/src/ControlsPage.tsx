import { useState } from 'react';
import type { Demo, Mode, Receipt } from './api';
import { ApiError, forget, message, readSaved, request, save } from './api';
import { usePolling } from './usePolling';
import { Badge, Heading, Panel, State } from './components';
type Sample = { specversion: string; id: string; source: string; type: string; datacontenttype: string; dataschema: string; data: { orderId: string; customerId: string; items: { sku: string; quantity: number }[] } };
export default function ControlsPage() {
  const [revision, setRevision] = useState(0); const demo = usePolling<Demo>('/demo', revision);
  const [pending, setPending] = useState<Sample | null>(() => readSaved('sample')); const [busy, setBusy] = useState(false); const [changing, setChanging] = useState('');
  const [error, setError] = useState(''); const [notice, setNotice] = useState(''); const [receipt, setReceipt] = useState<Receipt | null>(null);
  async function submit() {
    if (busy) return; setBusy(true); setError(''); setReceipt(null);
    try {
      const id = crypto.randomUUID();
      const event: Sample = pending ?? { specversion: '1.0', id: `dashboard-${id}`, source: 'urn:relay:dashboard:orders', type: 'dev.relay.order.created.v1', datacontenttype: 'application/json', dataschema: 'urn:relay:schema:order-created:1', data: { orderId: `order-${id}`, customerId: 'local-customer', items: [{ sku: 'RELAY-DEMO', quantity: 1 }] } };
      save('sample', event); setPending(event);
      const result = await request<Receipt>('/events', { method: 'POST', headers: { 'Content-Type': 'application/cloudevents+json' }, body: JSON.stringify(event) });
      if (result.id !== event.id || !result.eventId) throw new Error('Unexpected acceptance receipt. Retry the saved order to reconcile.');
      forget('sample'); setPending(null); setReceipt(result);
    } catch (cause) {
      setError(message(cause));
      // Definitive validation rejection: no accepted operation to reconcile.
      if (cause instanceof ApiError && [400, 413, 415, 422].includes(cause.status)) { forget('sample'); setPending(null); }
    } finally { setBusy(false); setRevision(n => n + 1); }
  }
  async function change(id: string, value: Mode) {
    setChanging(id); setError(''); setNotice('');
    try { await request(`/demo/destinations/${id}/mode?value=${value}`, { method: 'PUT' }); setNotice(`${id} set to ${value.toLowerCase().replaceAll('_', ' ')}. Existing dead letters require replay.`); }
    catch (cause) { setError(message(cause)); }
    finally { setChanging(''); setRevision(n => n + 1); }
  }
  return <><Heading title="Local controls" description="Submit real work, interrupt a receiver, and observe recovery." />
    {error && <p className="error-banner" role="alert">{error}</p>}{notice && <p role="status" className="success-banner">{notice}</p>}
    <Panel title="Submit a sample order" description="One canonical order event, routed independently to inventory and notifications."><div className="sample-grid"><div><p>Customer <strong>local-customer</strong> · SKU <strong>RELAY-DEMO</strong> · quantity <strong>1</strong></p><p>A new producer ID is generated for each accepted order. An uncertain response retains the exact event in this browser for safe retry.</p>{pending && <p className="mono">Saved producer ID: {pending.id}</p>}<button className="primary" disabled={busy} onClick={() => void submit()}>{busy ? 'Submitting order…' : pending ? 'Retry saved order' : 'Submit sample order'}</button></div><div className="sample-receipt">{receipt ? <><Badge value={receipt.duplicate ? 'DUPLICATE' : 'ACCEPTED'} /><p role="status">Order accepted by Relay. Delivery is asynchronous.</p><a className="text-link" href={`#event/${receipt.eventId}`}>Inspect accepted event</a><span className="subtext mono">{receipt.eventId}</span></> : <><h3>Follow the result</h3><p>The acceptance receipt will link to both destination deliveries and their processing history.</p></>}</div></div></Panel>
    <Panel title="Receiver availability" description="Fault modes exercise real HTTP failures and ambiguous timeouts. Readiness can remain UP."><State {...demo} />{demo.data && (!demo.data.enabled ? <p className="empty">Local failure controls are disabled. Enable relay.demo.controls-enabled only in your local environment.</p> : <><div className="destination-grid">{demo.data.destinations.map(d => <article className="destination-card" key={d.destinationId}><div className="card-title"><h3>{d.destinationId}</h3><Badge value={demo.error || !d.reachable ? 'UNKNOWN' : d.mode ?? 'UNKNOWN'} /></div><dl className="facts"><div><dt>Persistent effects</dt><dd>{d.effectCount ?? '—'}</dd></div><div><dt>Valid requests / rejected</dt><dd>{d.receivedRequests ?? '—'} / {d.rejectedRequests ?? '—'}</dd></div></dl>{!d.reachable && <p>{d.message}</p>}<div className="actions"><button aria-label={`Set ${d.destinationId} healthy`} disabled={!!changing || !!demo.error} onClick={() => void change(d.destinationId, 'HEALTHY')}>Set healthy</button><button className="danger" aria-label={`Return 503 from ${d.destinationId}`} disabled={!!changing || !!demo.error} onClick={() => void change(d.destinationId, 'UNAVAILABLE')}>Return 503</button><button className="danger" aria-label={`Timeout before commit on ${d.destinationId}`} disabled={!!changing || !!demo.error} onClick={() => void change(d.destinationId, 'TIMEOUT_BEFORE_COMMIT')}>Timeout before commit</button><button className="danger" aria-label={`Commit then timeout on ${d.destinationId}`} disabled={!!changing || !!demo.error} onClick={() => void change(d.destinationId, 'COMMIT_THEN_TIMEOUT')}>Commit then timeout</button></div></article>)}</div><p className="panel-note">Timeout before commit waits 3 seconds then returns 503 without an effect. Commit then timeout commits a new effect, then delays its response 3 seconds; duplicates return promptly. Mode is captured per request. Mode and request counters reset on receiver restart; inbox records and effects persist. Controls affect all deliveries to the chosen receiver. Restore healthy when finished.</p></>)}</Panel>
    <Panel title="Recover failed work"><div className="panel-body"><p>Transient failures retry automatically. Once a delivery reaches its retry limit or deadline, it appears in Dead letters. Restore the receiver, inspect that delivery, then replay it with its original idempotency key.</p><a className="text-link" href="#dead-letters">Inspect dead letters</a></div></Panel>
  </>;
}
