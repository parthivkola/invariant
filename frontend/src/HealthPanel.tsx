import { useEffect, useState } from 'react';

type Health = 'checking' | 'healthy' | 'unhealthy' | 'unavailable';

const healthLabels: Record<Health, string> = {
  checking: 'Checking',
  healthy: 'Healthy',
  unhealthy: 'Unhealthy',
  unavailable: 'Unavailable',
};

async function getHealth(signal: AbortSignal): Promise<Health> {
  const response = await fetch('/actuator/health', { signal, cache: 'no-store' });
  // Actuator can return 503 with a valid health status, so still read that response.
  if (!response.ok && response.status !== 503) {
    return 'unavailable';
  }

  const payload: unknown = await response.json();
  if (typeof payload !== 'object' || payload === null || !('status' in payload)
    || typeof payload.status !== 'string') {
    return 'unavailable';
  }

  return response.ok && payload.status === 'UP' ? 'healthy' : 'unhealthy';
}

export function HealthPanel() {
  const [health, setHealth] = useState<Health>('checking');
  const [checkCount, setCheckCount] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    // Abort an obsolete request when the view unmounts or the check changes.
    getHealth(controller.signal)
      .then((status) => {
        if (!controller.signal.aborted) {
          setHealth(status);
        }
      })
      .catch(() => {
        if (!controller.signal.aborted) {
          setHealth('unavailable');
        }
      });

    return () => controller.abort();
  }, [checkCount]);

  function refreshHealth() {
    // Keep the button focusable while preventing a second check from starting.
    if (health === 'checking') {
      return;
    }
    setHealth('checking');
    setCheckCount((count) => count + 1);
  }

  return (
    <section className="health-panel" aria-labelledby="health-heading">
      <div>
        <h2 id="health-heading">Backend health</h2>
        <p className="health-status" data-status={health} role="status">
          {healthLabels[health]}
        </p>
      </div>
      <button type="button" onClick={refreshHealth} aria-disabled={health === 'checking'}>
        Check again
      </button>
    </section>
  );
}
