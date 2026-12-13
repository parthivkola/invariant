import { useState, type FormEvent } from 'react';
import { Api, type Project, type ProjectSettings } from './api';
import { Failure } from './ui';

const defaults: ProjectSettings = {
  timeoutMs: 5000, concurrency: 5, responseCapBytes: 1048576, retentionDays: 30, mutationsEnabled: false,
};

const numbers = [
  ['timeoutMs', 'Request timeout (ms)', 2147483647],
  ['concurrency', 'Concurrency', 10],
  ['responseCapBytes', 'Response cap (bytes)', 1048576],
  ['retentionDays', 'Evidence retention (days)', 2147483647],
] as const;

type Draft = { id?: string; etag?: string; name: string; description: string; settings: ProjectSettings };

export function ProjectPanel({ api, projects, onSaved }: {
  api: Api; projects: Project[]; onSaved: (project: Project) => void;
}) {
  const [draft, setDraft] = useState<Draft | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState('');

  async function edit(id: string) {
    setBusy(true);
    setNotice('');
    setError(null);
    try {
      const { data, etag } = await api.request<Project>('/projects/' + id);
      const { timeoutMs, concurrency, responseCapBytes, retentionDays, mutationsEnabled } = data.settings;
      setDraft({ id, etag, name: data.name, description: data.description,
        settings: { timeoutMs, concurrency, responseCapBytes, retentionDays, mutationsEnabled } });
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  async function save(event: FormEvent) {
    event.preventDefault();
    if (!draft || busy) return;
    setBusy(true);
    setError(null);
    try {
      const { id, etag, ...body } = draft;
      const { data } = await api.request<Project>(id ? '/projects/' + id : '/projects',
        { method: id ? 'PATCH' : 'POST', etag, json: body });
      setDraft(null);
      onSaved(data);
      setNotice(id ? 'Project updated.' : 'Project created.');
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <>
    <div className="section-heading">
      <h1>Projects</h1>
      <button className="primary" disabled={busy} onClick={() => {
        setDraft({ name: '', description: '', settings: defaults });
        setError(null);
        setNotice('');
      }}>New project</button>
    </div>
    <Failure error={error} />
    {notice && <p role="status" className="message">{notice}</p>}
    {draft && <form className="panel form" aria-label={draft.id ? 'Edit project' : 'New project'} onSubmit={save}>
      <label>Project name<input autoFocus required value={draft.name}
        onChange={(event) => setDraft({ ...draft, name: event.target.value })} /></label>
      <label>Description<textarea rows={2} value={draft.description}
        onChange={(event) => setDraft({ ...draft, description: event.target.value })} /></label>
      <div className="field-grid">
        {numbers.map(([key, label, max]) => <label key={key}>{label}
          <input type="number" min="1" max={max} required value={draft.settings[key]}
            onChange={(event) => setDraft({ ...draft, settings: { ...draft.settings, [key]: Number(event.target.value) } })} />
        </label>)}
      </div>
      <label className="inline"><input type="checkbox" checked={draft.settings.mutationsEnabled}
        onChange={(event) => setDraft({ ...draft, settings: { ...draft.settings, mutationsEnabled: event.target.checked } })} />
        Allow mutation fixtures</label>
      <div className="actions"><button className="primary" disabled={busy}>Save project</button>
        <button type="button" disabled={busy} onClick={() => setDraft(null)}>Cancel</button></div>
    </form>}
    {projects.length ? <ul className="record-list panel">{projects.map((project) => <li key={project.id}>
      <div><strong>{project.name}</strong>
        {project.description && <p>{project.description}</p>}
        <small>{project.fixtureCount} active fixtures</small>
      </div>
      <button disabled={busy} onClick={() => void edit(project.id)}>Edit {project.name}</button>
    </li>)}</ul> : <p className="panel muted">Create a project to configure environments and fixtures.</p>}
  </>;
}
