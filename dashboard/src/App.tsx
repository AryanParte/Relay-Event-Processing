import { useEffect, useState } from 'react';
import OverviewPage from './OverviewPage';
import EventsPage, { EventPage } from './EventsPage';
import DeliveriesPage from './DeliveriesPage';
import DeliveryPage from './DeliveryPage';
import ControlsPage from './ControlsPage';
const sections = [['overview', 'Overview'], ['events', 'Events'], ['deliveries', 'Deliveries'], ['dead-letters', 'Dead letters'], ['controls', 'Local controls']];
export default function App() {
  const [route, setRoute] = useState(() => location.hash.slice(1) || 'overview');
  useEffect(() => { const navigate = () => { const value = location.hash.slice(1); if (value === 'main') return; setRoute(value || 'overview'); document.getElementById('main')?.focus(); window.scrollTo(0, 0); }; window.addEventListener('hashchange', navigate); return () => window.removeEventListener('hashchange', navigate); }, []);
  const [page, id] = route.split('/');
  const active = page === 'event' ? 'events' : page === 'delivery' ? 'deliveries' : page;
  const title = sections.find(s => s[0] === active)?.[1] ?? 'Overview';
  return <div className="app-shell"><a className="skip-link" href="#main" onClick={() => document.getElementById('main')?.focus()}>Skip to main content</a><aside className="sidebar" aria-label="Workspace"><a className="brand" href="#overview" aria-label="Relay overview"><img src="/relay.svg" width="36" height="36" alt="" /><span>relay<span className="brand-period">.</span></span></a><div className="workspace-label">OPERATIONS</div><nav aria-label="Main navigation">{sections.map(([path, label]) => <a key={path} className={`nav-item ${active === path ? 'active' : ''}`} href={`#${path}`} aria-current={active === path ? 'page' : undefined}>{label}</a>)}</nav><div className="sidebar-note"><p className="sidebar-note-title">Every delivery has a history.</p><p>Inspect attempts, understand failures, and recover accepted work.</p></div><div className="sidebar-footer">Local workspace</div></aside><div className="main-shell"><header className="topbar"><div className="breadcrumb"><span>Workspace</span><span>/</span><span>{title}</span></div><span className="environment-badge">LOCAL DEVELOPMENT</span></header><main id="main" tabIndex={-1}>{page === 'events' ? <EventsPage /> : page === 'event' && id ? <EventPage key={id} id={id} /> : page === 'delivery' && id ? <DeliveryPage key={id} id={id} /> : page === 'deliveries' || page === 'dead-letters' ? <DeliveriesPage key={route} dead={page === 'dead-letters'} destination={id} /> : page === 'controls' ? <ControlsPage /> : <OverviewPage />}<footer className="page-footer"><span>Relay · Resilient integration infrastructure</span><a className="text-link" href="/api/openapi.yaml">API reference</a></footer></main></div></div>;
}
