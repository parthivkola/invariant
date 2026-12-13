import { useCallback, useEffect, useState } from 'react';
import { Api, ApiError, type Issue } from './api';

export function Failure({ error }: { error: unknown }) {
  if (!error) return null;
  return (
    <div className="message error" role="alert">
      <p>{error instanceof Error ? error.message : 'The request failed.'}</p>
      {error instanceof ApiError && <>
        <Issues issues={error.details} />
        {error.correlationId && <small>Correlation ID {error.correlationId}</small>}
      </>}
    </div>
  );
}

export function Issues({ issues }: { issues: Issue[] }) {
  if (!issues.length) return null;
  return <ul className="issues">{issues.map(({ path, code }, index) =>
    <li key={index}><code>{path || '/'}</code> {code.replaceAll('_', ' ').toLowerCase()}</li>)}</ul>;
}

export function useCollection<T>(api: Api, path: string) {
  const [items, setItems] = useState<T[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [version, setVersion] = useState(0);
  const refresh = useCallback(() => setVersion((value) => value + 1), []);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError(null);
    api.list<T>(path).then((data) => {
      if (active) setItems(data);
    }).catch((failure) => {
      if (active) setError(failure);
    }).finally(() => {
      if (active) setLoading(false);
    });
    return () => { active = false; };
  }, [api, path, version]);

  return { items, loading, error, refresh };
}
