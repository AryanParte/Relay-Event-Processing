export type Health = 'UP' | 'DOWN';

export interface SystemSnapshot {
  application: string;
  version: string;
  stage: string;
  database: { status: Health; migration: string | null };
  services: { id: string; name: string; status: Health }[];
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isHealth(value: unknown): value is Health {
  return value === 'UP' || value === 'DOWN';
}

function isSnapshot(value: unknown): value is SystemSnapshot {
  if (!isRecord(value) || !isRecord(value.database) || !Array.isArray(value.services)) return false;
  return (
    typeof value.application === 'string' &&
    typeof value.version === 'string' &&
    typeof value.stage === 'string' &&
    isHealth(value.database.status) &&
    (value.database.migration === null || typeof value.database.migration === 'string') &&
    value.services.every(
      (service: unknown) =>
        isRecord(service) &&
        typeof service.id === 'string' &&
        typeof service.name === 'string' &&
        isHealth(service.status),
    )
  );
}

export async function fetchSystem(signal: AbortSignal): Promise<SystemSnapshot> {
  const response = await fetch('/api/v1/system', {
    signal,
    cache: 'no-store',
    headers: { Accept: 'application/json' },
  });
  if (!response.ok) {
    throw new Error(`The system check returned HTTP ${response.status}. Check that Relay is running, then refresh.`);
  }
  const body: unknown = await response.json();
  if (!isSnapshot(body)) {
    throw new Error('Relay returned an unexpected system response. Check the application version, then refresh.');
  }
  return body;
}
