import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { Api, type Project } from './api';
import { AgentPanel } from './AgentPanel';
import { BaselineDetail, Baselines } from './BaselinePanels';
import { CaseDetail } from './CasePanels';
import { EnvironmentPanel } from './EnvironmentPanel';
import { FixturePanel } from './FixturePanel';
import { HealthPanel } from './HealthPanel';
import { ImportPanel } from './ImportPanel';
import { changePage, useNavigation } from './navigation';
import { ProjectPanel } from './ProjectPanel';
import { OverviewPanel, ReplayAgain, RunDetail, RunHistory, SchedulePanel } from './RunPanels';
import { Failure, Link, Loading, Retry, useCollection } from './ui';

const sections = [
  ['overview', 'Overview', '◫'], ['projects', 'Projects', '▱'], ['fixtures', 'Test cases', '≡'],
  ['baselines', 'Baselines', '◇'], ['runs', 'Runs', '▷'], ['settings', 'Settings', '⚙'],
] as const;
const sectionFor: Record<string, string> = {
  environments: 'projects', import: 'fixtures', capture: 'baselines', baseline: 'baselines',
  replay: 'runs', run: 'runs', case: 'runs', agents: 'settings',
};
const sessionKey = 'invariant-workspace-csrf';

export function App() {
  const [csrf, setCsrf] = useState<string | null>(() => sessionStorage.getItem(sessionKey));
  const [expired, setExpired] = useState(false);
  const signOut = useCallback((reason = false) => {
    sessionStorage.removeItem(sessionKey);
    setExpired(reason);
    setCsrf(null);
  }, []);
  return csrf ? <Workspace csrf={csrf} signOut={signOut} /> : <>
    <header className="site-header"><div className="content wordmark"><span className="mark" aria-hidden="true" />Invariant</div></header>
    <main className="content workspace"><SignIn expired={expired} onSignIn={token => {
      sessionStorage.setItem(sessionKey, token);
      setExpired(false);
      setCsrf(token);
    }} /></main>
  </>;
}

function SignIn({ onSignIn, expired }: { onSignIn: (token: string) => void; expired: boolean }) {
  const [key, setKey] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  async function signIn(event: FormEvent) {
    event.preventDefault();
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      const { data } = await new Api().request<{ csrfToken: string }>('/local-session', { method: 'POST', json: { key } });
      onSignIn(data.csrfToken);
    } catch (failure) { setError(failure); }
    finally { setBusy(false); }
  }

  return <div className="login">
    <h1>Local workspace</h1>
    {expired && <p role="status" className="message">Your session expired. Sign in to continue.</p>}
    <form className="panel form" onSubmit={signIn}>
      <Failure error={error} />
      <label>Workspace key<input type="password" autoComplete="current-password" required
        value={key} onChange={event => setKey(event.target.value)} /></label>
      <div className="actions"><button className="primary" disabled={busy}>Sign in</button></div>
    </form>
    <HealthPanel />
  </div>;
}

function Workspace({ csrf, signOut }: { csrf: string; signOut: (expired?: boolean) => void }) {
  const api = useMemo(() => new Api(csrf, () => signOut(true)), [csrf, signOut]);
  const nav = useNavigation();
  const { items, error, loading, refresh } = useCollection<Project>(api, '/projects');
  const [notice, setNotice] = useState('');
  const [saved, setSaved] = useState<Project>();
  const main = useRef<HTMLElement>(null);
  const projects = saved && !items.some(item => item.id === saved.id) ? [saved, ...items] : items;
  const current = projects.find(item => item.id === nav.params.get('project')) ?? projects[0];
  const view = nav.params.get('view') ?? (current ? 'overview' : 'projects');
  const section = view === 'case' && nav.params.get('baseline') ? 'baselines' : sectionFor[view] ?? view;
  const headingKey = [view, current?.id, nav.params.get('run'), nav.params.get('baseline'), nav.params.get('result')].join(':');

  useEffect(() => {
    if (current && !nav.params.has('project')) nav.go({ project: current.id }, true);
  }, [current, nav]);

  useEffect(() => { if (view === 'projects') refresh(); }, [view, refresh]);

  useEffect(() => {
    const outlet = main.current;
    if (!outlet) return;
    let announced: HTMLHeadingElement | null = null;
    const focusHeading = () => {
      const heading = outlet.querySelector('h1');
      if (!heading || heading === announced) return;
      // Loading views can replace the initial heading. Preserve focus if the user has moved to a control.
      const active = document.activeElement;
      if (!announced || active === announced || active === document.body) {
        heading.tabIndex = -1;
        heading.focus();
      }
      announced = heading;
    };
    focusHeading();
    const observer = new MutationObserver(focusHeading);
    observer.observe(outlet, { childList: true, subtree: true });
    return () => observer.disconnect();
  }, [headingKey]);

  function selectProject(id: string) {
    // Filter cursors include the API's project and session scope.
    const clear = Object.fromEntries([...nav.params.keys()].filter(key => /Cursor(?:Back|Scope)?$/.test(key))
      .map(key => [key, null]));
    nav.go(changePage(sections.some(([name]) => name === section) ? section : 'overview',
      { ...clear, project: id, mode: null, status: null, verdict: null, commitSha: null,
        q: null, method: null, validation: null, fixtureStatus: null, severity: null }));
    setNotice('');
  }

  const context = current ? { api, project: current.id, nav } : undefined;
  return <div className="app-shell">
    <a className="skip-link" href="#workspace-main">Skip to content</a>
    <aside className="rail">
      <div className="rail-brand wordmark"><span className="mark" aria-hidden="true" /><span>Invariant</span></div>
      <nav aria-label="Workspace navigation" className="primary-nav">
        {sections.map(([id, title, icon]) => <Link key={id} nav={nav} to={changePage(id)}
          current={section === id} className="nav-link"><span className="nav-icon" aria-hidden="true">{icon}</span>
          <span className="nav-label">{title}</span></Link>)}
      </nav>
    </aside>
    <header className="topbar"><div className="wordmark mobile-brand"><span className="mark" aria-hidden="true" />Invariant</div>
      <div className="top-context">
        {current && <label htmlFor="active-project"><span className="sr-only">Active project</span>
          <select id="active-project" value={current.id} onChange={event => selectProject(event.target.value)}>
            {projects.map(project => <option key={project.id} value={project.id}>{project.name}</option>)}
          </select></label>}
        <button type="button" onClick={() => signOut()}>Switch session</button>
      </div></header>
    <main id="workspace-main" ref={main} className="workspace shell-main">
      <Retry error={error} retry={refresh} />
      {notice && <p role="status" className="message">{notice}</p>}
      {loading && projects.length === 0 && <Loading label="Loading projects…" />}
      {view === 'projects' ? <ProjectPanel api={api} projects={projects} onSaved={value => {
        setSaved(value); selectProject(value.id); refresh();
      }} openEnvironments={id => nav.go(changePage('environments', { project: id }))} />
        : !context ? <><h1>{sections.find(([name]) => name === section)?.[1] ?? 'Workspace'}</h1>
          {!loading && <p className="panel">Create a project to continue. <Link nav={nav} to={changePage('projects')}>Open projects</Link></p>}</>
          : <div className="view" key={headingKey}>
            {view === 'overview' && <OverviewPanel {...context} />}
            {view === 'environments' && <EnvironmentPanel api={api} project={context.project} />}
            {view === 'fixtures' && <FixturePanel {...context} openImport={() => nav.go(changePage('import'))} onChanged={refresh} />}
            {view === 'import' && <ImportPanel api={api} project={context.project} onImported={summary => {
              nav.go(changePage('fixtures')); setNotice(summary); refresh();
            }} />}
            {view === 'baselines' && <Baselines {...context} />}
            {view === 'capture' && <SchedulePanel {...context} mode="capture" />}
            {view === 'baseline' && <BaselineDetail {...context} id={nav.params.get('baseline') ?? ''} />}
            {view === 'runs' && <RunHistory {...context} />}
            {view === 'run' && <RunDetail {...context} id={nav.params.get('run') ?? ''} />}
            {view === 'case' && <CaseDetail api={api} nav={nav} id={nav.params.get('result') ?? ''} />}
            {view === 'replay' && (nav.params.get('replayFrom')
              ? <ReplayAgain {...context} run={nav.params.get('replayFrom')!} /> : <SchedulePanel {...context} mode="replay" />)}
            {view === 'agents' && <AgentPanel {...context} />}
            {view === 'settings' && <>
              <h1>Settings</h1><div className="panel section-stack">
                <div className="section-heading"><h2>Client agents</h2>
                  <Link nav={nav} to={changePage('agents')} className="button">Manage agents</Link></div>
                <div className="section-heading"><h2>Project configuration</h2>
                  <Link nav={nav} to={changePage('environments')} className="button">Configure environments</Link></div>
                <div><h2>CI release gate</h2><p className="muted">Hosted CI credentials and diagnosis are unavailable in this workspace.
                  Export redacted JSON or JUnit from a terminal run.</p></div>
                <HealthPanel />
              </div></>}
          </div>}
    </main>
  </div>;
}
