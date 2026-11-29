import type { ReactNode } from 'react';
export function Badge({ value }: { value: string }) { return <span className={`status tone-${value.toLowerCase()}`}>{value.replaceAll('_', ' ')}</span>; }
export function Time({ value }: { value: string | null | undefined }) { return value ? <time dateTime={value} title={value}>{new Date(value).toLocaleString()}</time> : <span>—</span>; }
export function State({ data, error, refresh }: { data?: unknown; error?: string; refresh: () => void }) {
  return error ? <div className="error-banner" role="alert"><div><strong>Current state unavailable</strong><p>{error} {data ? 'The last successful snapshot is shown below. Actions based on its state are disabled.' : ''}</p></div><button onClick={refresh}>Try again</button></div> : !data ? <p role="status" className="empty">Loading from Relay…</p> : null;
}
export function Panel({ title, description, children }: { title: string; description?: string; children: ReactNode }) { return <section className="panel"><div className="section-heading"><div><h2>{title}</h2>{description && <p>{description}</p>}</div></div>{children}</section>; }
export function Pager({ offset, more, onChange, label = 'results', size = 20 }: { offset: number; more: boolean; onChange: (n: number) => void; label?: string; size?: number }) {
  return <nav className="pager" aria-label={`${label} pagination`}><button disabled={offset === 0} onClick={() => onChange(Math.max(0, offset - size))}>Previous</button><span>{label} · page {Math.floor(offset / size) + 1}</span><button disabled={!more || offset + size > 10000} onClick={() => onChange(offset + size)}>Next</button></nav>;
}
export function Heading({ title, description, children }: { title: string; description: string; children?: ReactNode }) { return <div className="page-heading"><div><p className="eyebrow">OPERATIONS</p><h1>{title}</h1><p className="page-description">{description}</p></div>{children}</div>; }
export function Empty({ children }: { children: ReactNode }) { return <p className="empty">{children}</p>; }
export function LinkId({ id, kind = 'delivery' }: { id: string; kind?: 'delivery' | 'event' }) { return <a className="text-link mono" href={`#${kind}/${id}`} title={id}>{id.slice(0, 8)}</a>; }
