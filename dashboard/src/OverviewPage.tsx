import type { Circuits, Overview } from './api';
import { usePolling } from './usePolling';
import { Badge, Heading, Panel, State, Time } from './components';
import HealthPanel from './HealthPanel';
export default function OverviewPage() {
  const ledger = usePolling<Overview>('/overview');
  const worker = usePolling<Circuits>('/destinations');
  const data = ledger.data;
  return <><Heading title="System overview" description="Accepted work, delivery progress, and destination health."><a className="button primary" href="#controls">Submit an order</a></Heading>
    <State {...ledger} />
    {data && <><div className="metrics">{[['Accepted events', data.eventCount, 'events'], ['Delivered', data.states.DELIVERED, 'deliveries'], ['Active deliveries', data.activeCount, 'deliveries'], ['Dead letters', data.deadLetterCount, 'dead-letters']].map(([label, value, path]) => <a href={`#${path}`} className={`metric ${label === 'Dead letters' && Number(value) > 0 ? 'metric-attention' : ''}`} key={label}><span>{label}</span><strong>{Number(value).toLocaleString()}</strong><small>View {label === 'Accepted events' ? 'events' : 'deliveries'}</small></a>)}</div>
    <p className="snapshot-note">Ledger snapshot <Time value={data.observedAt} /> · {data.attemptCount} attempt reservations · {data.replayCount} accepted replays · oldest active {data.oldestActiveAgeSeconds == null ? '—' : `${Math.round(data.oldestActiveAgeSeconds)}s`}</p></>}
    <Panel title="Destinations" description="Circuit state and capacity are local to this Relay process. Ledger counts persist across restarts."><State {...worker} />
      {worker.data && <><p className="panel-note">Dispatcher {worker.data.enabled ? 'enabled' : 'disabled'}. Polling every 2 seconds while this view is open.</p><div className="destination-grid">{worker.data.destinations.map(d => { const counts = data?.destinations.find(row => row.destinationId === d.destinationId); return <article className="destination-card" key={d.destinationId}><div className="card-title"><h3>{d.destinationId}</h3><Badge value={worker.error ? 'UNKNOWN' : d.circuitState} /></div><dl className="facts"><div><dt>Active tasks</dt><dd>{d.inFlight} / {d.capacity}</dd></div><div><dt>Queued / active</dt><dd>{counts?.activeCount ?? '—'}</dd></div><div><dt>Dead letters</dt><dd>{counts?.states.DEAD_LETTER ?? '—'}</dd></div><div><dt>Circuit deferrals</dt><dd>{d.circuitDeferrals}</dd></div><div><dt>Dispatches / timeouts</dt><dd>{d.dispatches} / {d.timeouts}</dd></div><div><dt>Capacity deferrals</dt><dd>{d.capacityDeferrals}</dd></div></dl><a className="text-link" href={`#deliveries/${d.destinationId}`}>Inspect deliveries</a></article>; })}</div></>}
    </Panel><HealthPanel /></>;
}
