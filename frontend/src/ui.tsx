import type { Testbed } from './execution';
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import type { Navigation, QueryChange } from './navigation';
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

export function Status({ value }: { value: string }) {
  return <span className="status" data-state={value}><span aria-hidden="true" className="status-dot" />
    {value.replaceAll('_', ' ')}</span>;
}

export const formatTime = (value?: string | null) => value ? new Date(value).toLocaleString() : '—';

export function Loading({ label }: { label: string }) {
  return <div className="panel skeleton" role="status"><span>{label}</span><i /><i /><i /></div>;
}

export function useResource<T>(api: Api, path: string | null, interval = 0) {
  const [record, setRecord] = useState<{ path: string; data: T; etag?: string }>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(true);
  const [generation, setGeneration] = useState(0);
  const refresh = useCallback(() => setGeneration(value => value + 1), []);
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    let timer: number | undefined;
    async function read(current: string) {
      setBusy(true);
      try {
        const value = await api.request<T>(current, { signal: controller.signal });
        if (controller.signal.aborted) return;
        setRecord({ path: current, ...value });
        setError(null);
      } catch (problem) {
        if (!controller.signal.aborted) setError(problem);
      } finally {
        if (!controller.signal.aborted) {
          setBusy(false);
          if (interval) timer = window.setTimeout(() => void read(current), interval);
        }
      }
    }
    setError(null);
    void read(path);
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [api, path, interval, generation]);
  const current = record?.path === path ? record : undefined;
  return { data: current?.data, etag: current?.etag, error, busy, refresh };
}

export function usePage<T>(api: Api, path: string | null, nav: Navigation, key: string, interval = 0) {
  const inScope = path !== null && nav.params.get(key + 'Scope') === path;
  const cursor = inScope ? nav.params.get(key) : null;
  const previous = inScope ? nav.params.get(key + 'Back')?.split(',') ?? [] : [];
  const query = new URLSearchParams({ limit: '25' });
  if (cursor) query.set('cursor', cursor);
  const resource = useResource<{ items: T[]; nextCursor: string | null }>(
    api, path && path + (path.includes('?') ? '&' : '?') + query, interval);
  return { ...resource, items: resource.data?.items ?? [], controls: {
    previous: cursor ? () => nav.go({ [key]: previous.at(-1), [key + 'Back']: previous.slice(0, -1).join(',') }) : undefined,
    next: resource.data?.nextCursor ? () => nav.go({
      [key]: resource.data?.nextCursor, [key + 'Back']: cursor ? [...previous, cursor].join(',') : previous.join(','),
      [key + 'Scope']: path,
    }) : undefined,
    first: cursor ? () => nav.go({ [key]: null, [key + 'Back']: null }) : undefined,
  } };
}

export function Pager({ previous, next }: { previous?: () => void; next?: () => void }) {
  if (!previous && !next) return null;
  return <nav className="actions pagination" aria-label="Pagination">
    <button type="button" disabled={!previous} onClick={previous}>Previous page</button>
    <button type="button" disabled={!next} onClick={next}>Next page</button>
  </nav>;
}

export function Retry({ error, retry, first }: { error: unknown; retry: () => void; first?: () => void }) {
  if (!error) return null;
  return <div className="form"><Failure error={error} /><div className="actions">
    <button type="button" onClick={retry}>Retry</button>
    {error instanceof ApiError && error.code === 'INVALID_CURSOR' && first &&
      <button type="button" onClick={first}>Return to first page</button>}
  </div></div>;
}

export function Link({ nav, to, children, className, current }: {
  nav: Navigation; to: QueryChange; children: ReactNode; className?: string; current?: boolean;
}) {
  return <a className={className} href={nav.href(to)} aria-current={current ? 'page' : undefined}
    onClick={event => {
      if (event.button === 0 && !event.ctrlKey && !event.metaKey && !event.altKey && !event.shiftKey) {
        event.preventDefault();
        nav.go(to);
      }
    }}>{children}</a>;
}

export function Modal({ title, children, close, drawer = false, busy = false }: {
  title: string; children: ReactNode; close: () => void; drawer?: boolean; busy?: boolean;
}) {
  const node = useRef<HTMLDialogElement>(null);
  const label = useId();
  useEffect(() => {
    const dialog = node.current;
    const trigger = document.activeElement;
    dialog?.showModal();
    return () => {
      dialog?.close();
      if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus();
    };
  }, []);
  return <dialog ref={node} className={drawer ? 'dialog drawer' : 'dialog'} aria-labelledby={label}
    onCancel={event => { event.preventDefault(); if (!busy) close(); }}>
    <div className="section-heading"><h2 id={label}>{title}</h2>
      <button type="button" disabled={busy} onClick={close}>Close</button></div>
    {children}
  </dialog>;
}

export function useWrite() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState('');
  const inFlight = useRef(false);
  const recoveredKey = useRef({ fingerprint: '', key: '' });
  function key(payload: unknown) {
    const fingerprint = JSON.stringify(payload);
    if (recoveredKey.current.fingerprint !== fingerprint) {
      recoveredKey.current = { fingerprint, key: crypto.randomUUID() };
    }
    return recoveredKey.current.key;
  }
  async function run(work: () => Promise<void>) {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(true);
    setError(null);
    setNotice('');
    try { await work(); } catch (problem) { setError(problem); }
    finally { inFlight.current = false; setBusy(false); }
  }
  return { busy, error, notice, setNotice, key, run };
}

export function focusField(form: HTMLFormElement, path?: string) {
  const addressed = path && [...form.querySelectorAll<HTMLElement>('[data-field]')]
    .find(field => field.dataset.field === '/' || path === field.dataset.field || path.startsWith(field.dataset.field + '/'));
  (addressed || form.querySelector<HTMLElement>('input, select, textarea'))?.focus();
}

export function focusIssue(form: HTMLFormElement, problem: unknown) {
  focusField(form, problem instanceof ApiError ? problem.details[0]?.path : undefined);
}

export function TestbedDetails({ value, title = 'Testbed conditions' }: { value: Testbed; title?: string }) {
  return <div><h3>{title}</h3><dl className="metadata">
    {Object.entries({
      'Seed version': value.seedVersion, 'Dependency version': value.dependencyVersion,
      'Settings version': value.settingsVersion, Concurrency: value.concurrency,
      Isolation: value.isolationConfirmed === undefined ? undefined : value.isolationConfirmed ? 'Confirmed' : 'Unconfirmed',
      Reset: value.resetConfirmed === undefined ? undefined : value.resetConfirmed ? 'Confirmed' : 'Unconfirmed',
    }).map(([label, data]) => <div key={label}><dt>{label}</dt><dd>{data ?? 'Unreported'}</dd></div>)}
  </dl></div>;
}
