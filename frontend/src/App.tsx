import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { Api, ApiError, type Project } from './api';
import { AgentPanel } from './AgentPanel';
import { WorkspaceMembers } from './WorkspaceMembers';
import { BaselineDetail, Baselines } from './BaselinePanels';
import { CaseDetail } from './CasePanels';
import { CiCredentials } from './CiCredentials';
import { EnvironmentPanel } from './EnvironmentPanel';
import { FixturePanel } from './FixturePanel';
import { HealthPanel } from './HealthPanel';
import { ImportPanel } from './ImportPanel';
import { LlmSettingsPanel } from './LlmSettingsPanel';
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
const inviteKey = 'invariant-pending-invite';

type Session = {
  hosted: boolean;
  publicRegistration?: boolean;
  csrfToken: string | null;
  activeWorkspace: string | null;
  workspaces: { id: string; name: string; role: string }[];
};

export function App() {
  const [session, setSession] = useState<Session>();
  const [error, setError] = useState<unknown>(null);
  const [expired, setExpired] = useState(false);
  const [invite, setInvite] = useState(() => sessionStorage.getItem(inviteKey) ?? '');
  useEffect(() => {
    function readInvite() {
      // Fragments stay in the browser. Keep the code through the identity provider redirect.
      const token = new URLSearchParams(location.hash.slice(1)).get('invite');
      if (token === null) return;
      if (/^[A-Za-z0-9_-]{43}$/.test(token)) {
        sessionStorage.setItem(inviteKey, token);
        setInvite(token);
      }
      history.replaceState(null, '', location.pathname + location.search);
    }
    readInvite();
    window.addEventListener('hashchange', readInvite);
    return () => window.removeEventListener('hashchange', readInvite);
  }, []);
  function clearInvite() {
    sessionStorage.removeItem(inviteKey);
    setInvite('');
  }
  const refresh = useCallback(async () => {
    try {
      const { data } = await new Api().request<Session>('/session');
      setSession(data);
      setError(null);
    } catch (failure) { setError(failure); }
  }, []);
  useEffect(() => { void refresh(); }, [refresh]);
  const signOut = useCallback(async (reason = false) => {
    let providerLogoutUrl: string | undefined;
    if (!reason && session?.csrfToken) {
      try {
        ({ providerLogoutUrl } = await new Api(session.csrfToken).request('/session/logout', { method: 'POST' }));
      }
      catch (failure) { setError(failure); return; }
    }
    if (!reason) {
      sessionStorage.removeItem(inviteKey);
      setInvite('');
    }
    setExpired(reason);
    setSession(current => current ? { ...current, csrfToken: null, activeWorkspace: null, workspaces: [] } : current);
    // Fetch clears the app session. A browser navigation lets Cognito clear its own cookie.
    if (providerLogoutUrl) location.assign(providerLogoutUrl);
  }, [session?.csrfToken]);

  const [choosing, setChoosing] = useState(false);
  if (session?.csrfToken && (!session.hosted || (session.activeWorkspace && !choosing && !invite))) {
    return <Workspace key={session.activeWorkspace ?? 'local'} csrf={session.csrfToken}
      signOut={signOut} membership={session.workspaces.find(item => item.id === session.activeWorkspace)} switchWorkspace={session.hosted ? () => setChoosing(true) : undefined} />;
  }
  return <>
    <header className="site-header"><div className="content wordmark"><span className="mark" aria-hidden="true" />Invariant</div></header>
    <main className="content workspace">
      <Retry error={error} retry={refresh} />
      {!session && !error && <Loading label="Loading session" />}
      {session?.hosted && (session.csrfToken && !expired ? <WorkspacePicker session={session} invite={invite}
        onCancelInvite={clearInvite} onChange={async () => {
        await refresh();
        clearInvite();
        setChoosing(false);
        const clean = new URL(window.location.href);
        clean.search = '';
        history.replaceState(null, '', clean.pathname);
      }} signOut={() => { void signOut(); }} /> :
        <div className="login"><section className="panel section-stack">
          <h1>Welcome to Invariant</h1>
          {invite && <p>Use the email address that received your workspace invitation.</p>}
          {new URLSearchParams(location.search).has('verifyEmail') &&
            <p role="status">Verify your email using the code Cognito sent, then sign in.</p>}
          {(expired || new URLSearchParams(location.search).has('signInFailed')) &&
            <p role="status">Sign in again with your verified email to continue.</p>}
          {session.publicRegistration && <p>Create an account with your email. You’ll receive a verification code before you can create or join a workspace.</p>}
          <div className="auth-actions">
            <a className="button primary" href="/oauth2/authorization/cognito">Sign in</a>
            {session.publicRegistration && <a className="button" href="/oauth2/signup/cognito">Create account</a>}
          </div>
        </section></div>)}
      {session && !session.hosted && <SignIn expired={expired} onSignIn={token => {
        setExpired(false);
        setSession({ ...session, csrfToken: token });
      }} />}
    </main>
  </>;
}

function WorkspacePicker({ session, invite, onCancelInvite, onChange, signOut }: {
  session: Session; invite: string; onCancelInvite: () => void; onChange: () => Promise<void>; signOut: () => void;
}) {
  const [name, setName] = useState('');
  const [manualCode, setManualCode] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  async function submit(path: string, json: unknown) {
    setBusy(true);
    setError(null);
    try {
      await new Api(session.csrfToken ?? undefined).request(path, { method: 'POST', json });
      await onChange();
    } catch (failure) {
      if (path === '/workspaces/invitations/accept' && failure instanceof ApiError && failure.status === 404) {
        setError(new ApiError(failure.status, failure.code,
          'This invitation could not be accepted. Sign in with the invited email or ask the workspace owner for a new link.',
          failure.details, failure.correlationId));
      } else {
        setError(failure);
      }
    }
    finally { setBusy(false); }
  }
  return <div className="login section-stack">
    <h1>{session.workspaces.length ? 'Choose a workspace' : 'Set up your workspace'}</h1><Failure error={error} />
    {session.workspaces.map(workspace => <button key={workspace.id} disabled={busy}
      onClick={() => void submit('/workspaces/select', { id: workspace.id })}>{workspace.name}</button>)}
    <form className="panel form" onSubmit={event => { event.preventDefault(); void submit('/workspaces', { name }); }}>
      <label>Workspace name<input required maxLength={100} value={name} onChange={event => setName(event.target.value)} /></label>
      <button disabled={busy}>Create workspace</button>
    </form>
    <details className="panel" open={invite ? true : undefined}>
      <summary>Have an invitation?</summary>
      <form className="form" onSubmit={event => {
        event.preventDefault();
        void submit('/workspaces/invitations/accept', { token: manualCode || invite });
      }}>
        <label>Invitation code<input required type="password" autoComplete="off" value={manualCode || invite}
          onChange={event => { setManualCode(event.target.value); if (invite) onCancelInvite(); }} /></label>
        <button disabled={busy}>Accept invitation</button>
        {invite && <button disabled={busy} type="button" onClick={onCancelInvite}>Dismiss invitation</button>}
      </form>
    </details>
    <button onClick={signOut}>Sign out</button>
  </div>;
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

function Workspace({ csrf, signOut, switchWorkspace, membership }: {
  csrf: string; signOut: (expired?: boolean) => void; switchWorkspace?: () => void;
  membership?: Session['workspaces'][number];
}) {
  const workspaceId = membership?.id;
  const api = useMemo(() => new Api(csrf, () => signOut(true), workspaceId), [csrf, signOut, workspaceId]);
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

  const canManage = !membership || membership.role === 'OWNER';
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
        {switchWorkspace && <button type="button" onClick={switchWorkspace}>Switch workspace</button>}
        <button type="button" onClick={() => signOut()}>{switchWorkspace ? 'Sign out' : 'Switch session'}</button>
      </div></header>
    <main id="workspace-main" ref={main} className="workspace shell-main">
      <Retry error={error} retry={refresh} />
      {notice && <p role="status" className="message">{notice}</p>}
      {loading && projects.length === 0 && <Loading label="Loading projects…" />}
      {loading && projects.length === 0 && !nav.params.has('view') ? null : view === 'projects' ? <ProjectPanel api={api} projects={projects} canManage={canManage} onSaved={value => {
        setSaved(value); selectProject(value.id); refresh();
      }} openEnvironments={id => nav.go(changePage('environments', { project: id }))} />
        : view === 'settings' ? <div className="view">
          <h1>Settings</h1>
          {membership?.role === 'OWNER' && <WorkspaceMembers api={api} workspace={membership.id} />}
          <div className="panel section-stack">
            {current ? <>
              <div className="section-heading"><h2>Client agents</h2>
                <Link nav={nav} to={changePage('agents')} className="button">Manage agents</Link></div>
              <div className="section-heading"><h2>Project configuration</h2>
                <Link nav={nav} to={changePage('environments')} className="button">Configure environments</Link></div>
              {canManage && <LlmSettingsPanel api={api} projectId={current.id} />}
              {canManage && <CiCredentials api={api} project={current.id} />}
            </> : !loading && <p>
              {canManage ? 'Create a project to configure environments and agents.' : 'Project settings appear when a project is available.'}{' '}
              <Link nav={nav} to={changePage('projects')}>Open projects</Link>
            </p>}
            <HealthPanel />
          </div>
        </div>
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
            {view === 'agents' && <AgentPanel {...context} canManage={canManage} />}
          </div>}
    </main>
  </div>;
}
