import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { fetchSystem } from './system';
import type { Health, SystemSnapshot } from './system';

type IconName = 'overview' | 'refresh' | 'database' | 'box' | 'notification' | 'check' | 'warning' | 'layers' | 'activity';

function Icon({ name, className = '' }: { name: IconName; className?: string }) {
  const paths: Record<IconName, ReactNode> = {
    overview: <><rect x="3" y="3" width="7" height="7" rx="1.5" /><rect x="14" y="3" width="7" height="7" rx="1.5" /><rect x="3" y="14" width="7" height="7" rx="1.5" /><rect x="14" y="14" width="7" height="7" rx="1.5" /></>,
    refresh: <><path d="M20 7v5h-5M4 17v-5h5" /><path d="M6.1 6.1A8 8 0 0 1 19 9l1 3M4 12l1 3a8 8 0 0 0 12.9 2.9" /></>,
    database: <><ellipse cx="12" cy="5" rx="8" ry="3" /><path d="M4 5v14c0 1.7 3.6 3 8 3s8-1.3 8-3V5M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3" /></>,
    box: <><path d="m12 3 9 5-9 5-9-5 9-5ZM3 8v9l9 5 9-5V8M12 13v9M7.5 5.5l9 5" /></>,
    notification: <><path d="M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9M10 21h4" /></>,
    check: <path d="m6 12 4 4 8-8" />,
    warning: <><path d="m12 3 10 18H2L12 3ZM12 9v5" /><path d="M12 17h.01" /></>,
    layers: <><path d="m12 3 10 5-10 5L2 8l10-5ZM2 12l10 5 10-5M2 16l10 5 10-5" /></>,
    activity: <path d="M2 12h5l3-8 4 16 3-8h5" />,
  };
  return <svg className={`icon ${className}`} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{paths[name]}</svg>;
}

function Status({ value }: { value: Health | 'UNKNOWN' | 'CHECKING' }) {
  const label = { UP: 'Available', DOWN: 'Unavailable', UNKNOWN: 'Unknown', CHECKING: 'Checking' }[value];
  return <span className={`status status-${value.toLowerCase()}`}><span className="status-dot" />{label}</span>;
}

export default function HealthPanel() {
  const [snapshot, setSnapshot] = useState<SystemSnapshot | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [checkedAt, setCheckedAt] = useState<Date | null>(null);
  const activeRequest = useRef<AbortController | null>(null);

  const refresh = useCallback(async () => {
    activeRequest.current?.abort();
    const controller = new AbortController();
    activeRequest.current = controller;
    setLoading(true);
    let timedOut = false;
    const timer = window.setTimeout(() => { timedOut = true; controller.abort(); }, 12_000);
    try {
      const result = await fetchSystem(controller.signal);
      if (activeRequest.current !== controller) return;
      setSnapshot(result);
      setCheckedAt(new Date());
      setError(null);
    } catch (cause: unknown) {
      if (activeRequest.current !== controller || (controller.signal.aborted && !timedOut)) return;
      setError(timedOut
        ? 'The system check timed out. Check that Relay and its dependencies are running, then refresh.'
        : cause instanceof Error && cause.message.startsWith('The system check')
          ? cause.message
          : cause instanceof Error && cause.message.startsWith('Relay returned')
            ? cause.message
            : 'Unable to reach Relay. Check that the application is running, then refresh.');
    } finally {
      window.clearTimeout(timer);
      if (activeRequest.current === controller) setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refresh();
    return () => {
      activeRequest.current?.abort();
      activeRequest.current = null;
    };
  }, [refresh]);

  const hasCurrentSnapshot = snapshot !== null && !error;
  const dependencies = [
    { id: 'database', name: 'PostgreSQL', role: 'Platform storage', detail: snapshot?.database.migration ? `Schema migration ${snapshot.database.migration}` : 'Migration status unavailable', status: snapshot?.database.status, icon: 'database' as IconName },
    ...(snapshot?.services ?? [
      { id: 'inventory', name: 'Inventory', status: undefined },
      { id: 'notifications', name: 'Notifications', status: undefined },
    ]).map((service) => ({ ...service, role: 'Downstream service', detail: service.id === 'inventory' ? 'Inventory receiver' : service.id === 'notifications' ? 'Notification receiver' : 'Configured receiver', icon: (service.id === 'inventory' ? 'box' : 'notification') as IconName })),
  ];
  const unavailable = dependencies.filter((item) => item.status === 'DOWN').length;
  const allAvailable = hasCurrentSnapshot && unavailable === 0;
  const healthTitle = error ? 'System check unavailable' : !snapshot ? 'Checking your workspace' : allAvailable ? 'Platform services are available' : 'A dependency needs attention';
  const healthDescription = error
    ? 'Current dependency health is unknown. Refresh after checking the application.'
    : !snapshot
      ? 'Connecting to Relay and checking its configured dependencies.'
      : allAvailable
        ? `Relay can reach all ${dependencies.length} configured dependencies.`
        : `${unavailable} of ${dependencies.length} dependencies ${unavailable === 1 ? 'is' : 'are'} unavailable. Review the checks below.`;

  return <section className="health-section" aria-label="Dependency health checks">
    <div className="section-heading"><div><h2>Dependency health</h2><p>Readiness checks are separate from simulated business failures.</p></div><button type="button" onClick={() => void refresh()} disabled={loading}>{loading ? 'Checking…' : 'Refresh status'}</button></div>
          {error && <div className="error-banner" role="alert"><Icon name="warning" /><p>{error}</p></div>}

          <section className={`health-panel ${error || (hasCurrentSnapshot && unavailable > 0) ? 'health-attention' : ''}`} aria-labelledby="health-title" aria-busy={loading}>
            <div className="health-summary"><div className={`health-icon ${allAvailable ? 'is-healthy' : error || unavailable ? 'is-attention' : ''}`}><Icon name={allAvailable ? 'check' : error || unavailable ? 'warning' : 'activity'} /></div><div aria-live="polite" aria-atomic="true"><h2 id="health-title">{healthTitle}</h2><p>{healthDescription}</p></div></div>
            <dl className="system-details"><div><dt>Application</dt><dd>{snapshot?.application ?? 'Relay'}</dd></div><div><dt>Build stage</dt><dd className="stage-value">{snapshot?.stage ?? 'Awaiting response'}</dd></div><div><dt>Version</dt><dd className="mono">{snapshot?.version ?? 'Awaiting response'}</dd></div><div><dt>{error ? 'Last successful check' : 'Last checked'}</dt><dd>{checkedAt ? <time dateTime={checkedAt.toISOString()} title={checkedAt.toLocaleString()}>{checkedAt.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })}</time> : 'Not yet checked'}</dd></div></dl>
          </section>

          <section className="dependencies-panel" aria-labelledby="dependencies-title"><div className="section-heading"><div><h2 id="dependencies-title">Dependency health</h2><p>Connection checks from the Relay application.</p></div><span className="section-caption">{loading ? 'Checking now' : error ? 'Current status unknown' : 'Checked on refresh'}</span></div><div className="table-scroll"><table><thead><tr><th scope="col">Service</th><th scope="col">Responsibility</th><th scope="col">Status</th></tr></thead><tbody>{dependencies.map((dependency) => <tr key={dependency.id}><th scope="row"><div className="service-cell"><div className="service-icon"><Icon name={dependency.icon} /></div><div><span className="service-name">{dependency.name}</span><span className="service-description">{dependency.detail}</span></div></div></th><td>{dependency.role}</td><td><Status value={error ? 'UNKNOWN' : dependency.status ?? (loading ? 'CHECKING' : 'UNKNOWN')} /></td></tr>)}</tbody></table></div></section>

  </section>;
}
