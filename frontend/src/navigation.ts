import { useCallback, useEffect, useRef, useState } from 'react';

export type QueryChange = Record<string, string | null | undefined>;
export type Navigation = {
  params: URLSearchParams;
  href: (change: QueryChange) => string;
  go: (change: QueryChange, replace?: boolean) => void;
};

export function useNavigation(): Navigation {
  const [search, setSearch] = useState(window.location.search);
  const beforePop = useRef(search);
  beforePop.current = search;
  useEffect(() => {
    const sync = () => {
      if (!window.dispatchEvent(new Event('invariant:navigate', { cancelable: true }))) {
        window.history.pushState(null, '', window.location.pathname + beforePop.current);
        return;
      }
      setSearch(window.location.search);
    };
    window.addEventListener('popstate', sync);
    return () => window.removeEventListener('popstate', sync);
  }, []);
  const href = useCallback((change: QueryChange) => {
    const query = new URLSearchParams(search);
    for (const [key, value] of Object.entries(change)) {
      if (value) query.set(key, value);
      else query.delete(key);
    }
    return window.location.pathname + (query.size ? '?' + query : '');
  }, [search]);
  const go = useCallback((change: QueryChange, replace = false) => {
    const url = href(change);
    if (url === window.location.pathname + window.location.search) return;
    if (!window.dispatchEvent(new Event('invariant:navigate', { cancelable: true }))) return;
    window.history[replace ? 'replaceState' : 'pushState'](null, '', url);
    setSearch(window.location.search);
  }, [href]);
  return { params: new URLSearchParams(search), href, go };
}

export const changePage = (view: string, params: QueryChange = {}): QueryChange => ({
  view, run: null, result: null, finding: null, evidence: null, baseline: null, editFixture: null,
  replayFrom: null, selectedCase: null, useBaseline: null, snapshot: null, reviewFinding: null, ...params,
});

export function filters(params: URLSearchParams, names: string[]) {
  const query = new URLSearchParams();
  for (const name of names) {
    const value = params.get(name);
    if (value) query.set(name, value);
  }
  return query;
}
