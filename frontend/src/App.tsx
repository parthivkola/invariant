import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { Api, type Project } from './api';
import { EnvironmentPanel } from './EnvironmentPanel';
import { FixturePanel } from './FixturePanel';
import { HealthPanel } from './HealthPanel';
import { ImportPanel } from './ImportPanel';
import { ProjectPanel } from './ProjectPanel';
import { Failure, useCollection } from './ui';

const tabs = ['Projects', 'Environments', 'Fixtures', 'Import JSON'] as const;
type Section = typeof tabs[number];

export function App() {
  const [csrf, setCsrf] = useState<string | null>(null);
  return <>
    <header className="site-header"><div className="content wordmark">Invariant</div></header>
    <main className="content workspace">
      {csrf ? <Workspace csrf={csrf} signOut={() => setCsrf(null)} /> : <SignIn onSignIn={setCsrf} />}
    </main>
  </>;
}

function SignIn({ onSignIn }: { onSignIn: (token: string) => void }) {
  const [key, setKey] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  async function signIn(event: FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const { data } = await new Api().request<{ csrfToken: string }>('/local-session', { method: 'POST', json: { key } });
      onSignIn(data.csrfToken);
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <div className="login">
    <h1>Local workspace</h1>
    <form className="panel form" onSubmit={signIn}>
      <Failure error={error} />
      <label>Workspace key<input type="password" autoComplete="current-password" required
        value={key} onChange={(event) => setKey(event.target.value)} /></label>
      <div className="actions"><button className="primary" disabled={busy}>Sign in</button></div>
    </form>
    <HealthPanel />
  </div>;
}

function Workspace({ csrf, signOut }: { csrf: string; signOut: () => void }) {
  const api = useMemo(() => new Api(csrf), [csrf]);
  const { items, error, loading, refresh } = useCollection<Project>(api, '/projects');
  const [projectId, setProjectId] = useState('');
  const [section, setSection] = useState<Section>('Projects');
  const [notice, setNotice] = useState('');
  const panel = useRef<HTMLDivElement>(null);
  const project = items.find((item) => item.id === projectId) ?? items[0];

  useEffect(() => {
    const heading = panel.current?.querySelector('h1');
    if (heading) {
      heading.tabIndex = -1;
      heading.focus();
    }
  }, [section]);

  function navigate(next: Section) {
    setNotice('');
    setSection(next);
  }

  return <>
    <div className="workspace-bar">
      <nav className="tabs" aria-label="Workspace">
        {tabs.map((tab) => <button key={tab} className="tab" aria-current={section === tab ? 'page' : undefined}
          disabled={tab !== 'Projects' && !project} onClick={() => navigate(tab)}>{tab}</button>)}
      </nav>
      <div className="actions workspace-context">
        {project && <label htmlFor="active-project">Project<select id="active-project" aria-label="Active project" value={project.id}
          onChange={(event) => { setProjectId(event.target.value); setNotice(''); }}>
          {items.map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
        </select></label>}
        <button onClick={signOut}>Switch workspace session</button>
      </div>
    </div>
    <Failure error={error} />
    {error ? <button onClick={refresh}>Retry loading projects</button> : null}
    {loading && items.length === 0 && <p role="status">Loading projects…</p>}
    {notice && <p role="status" className="message">{notice}</p>}
    <div key={section + (section === 'Projects' ? '' : project?.id)} ref={panel}>
      {section === 'Projects' && <ProjectPanel api={api} projects={items} onSaved={(saved) => {
        setProjectId(saved.id); refresh();
      }} />}
      {section === 'Environments' && project && <EnvironmentPanel api={api} project={project.id} />}
      {section === 'Fixtures' && project && <FixturePanel api={api} project={project.id}
        openImport={() => navigate('Import JSON')} onChanged={refresh} />}
      {section === 'Import JSON' && project && <ImportPanel api={api} project={project.id} onImported={(summary) => {
        setNotice(summary); setSection('Fixtures'); refresh();
      }} />}
    </div>
  </>;
}
