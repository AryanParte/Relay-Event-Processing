import { useEffect, useState } from 'react';
import { message, request } from './api';

/** One request at a time; discard results after navigation or filter changes. */
export function usePolling<T>(path: string, revision = 0) {
  const [result, setResult] = useState<{ path: string; data?: T; error?: string; at?: Date }>({ path });
  const [tick, setTick] = useState(0);
  useEffect(() => {
    let disposed = false;
    let timer: ReturnType<typeof setTimeout>;
    const controller = new AbortController();
    const poll = async () => {
      try {
        const data = await request<T>(path, { signal: controller.signal });
        if (!disposed) setResult({ path, data, at: new Date() });
      } catch (error) {
        if (!disposed) setResult(previous => ({ ...(previous.path === path ? previous : {}), path, error: message(error) }));
      } finally {
        if (!disposed) timer = setTimeout(() => { if (document.hidden) timer = setTimeout(poll, 2000); else void poll(); }, 2000);
      }
    };
    void poll();
    return () => { disposed = true; controller.abort(); clearTimeout(timer); };
  }, [path, tick, revision]);
  const current = result.path === path ? result : { path };
  return { ...current, refresh: () => setTick(n => n + 1) };
}
