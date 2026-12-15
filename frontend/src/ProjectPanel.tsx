import { useState, type FormEvent } from 'react';
import { Api, type Project, type ProjectSettings } from './api';
import { Failure, focusIssue, Modal, Status } from './ui';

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

export function ProjectPanel({ api, projects, onSaved, openEnvironments, canManage }: {
  api: Api; projects: Project[]; canManage: boolean; onSaved: (project: Project) => void; openEnvironments: (id: string) => void;
}) {
  const [draft, setDraft] = useState<Draft | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState('');
  const [confirm, setConfirm] = useState(false);

  async function edit(id: string) {
    setBusy(true);
    setNotice('');
    setError(null);
    try {
      const { data, etag } = await api.request<Project>('/projects/' + id);
      const { timeoutMs, concurrency, responseCapBytes, retentionDays, mutationsEnabled, latencyGateEnabled, diagnosisEnabled } = data.settings;
      setDraft({ id, etag, name: data.name, description: data.description,
        settings: { timeoutMs, concurrency, responseCapBytes, retentionDays, mutationsEnabled, latencyGateEnabled, diagnosisEnabled } });
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!draft || busy) return;
    const form = event.currentTarget;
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
      focusIssue(form, failure);
    } finally {
      setBusy(false);
    }
  }

  return <>
    <div className="section-heading">
      <h1>Projects</h1>
      {canManage && <button className="primary" disabled={busy} onClick={() => {
        setDraft({ name: '', description: '', settings: defaults });
        setError(null);
        setNotice('');
      }}>New project</button>}
    </div>
    <Failure error={error} />
    {notice && <p role="status" className="message">{notice}</p>}
    {draft && <form className="panel form" aria-label={draft.id ? 'Edit project' : 'New project'} onSubmit={save}>
      <label>Project name<input data-field="/name" autoFocus required value={draft.name}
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
        onChange={event => event.target.checked ? setConfirm(true)
          : setDraft({ ...draft, settings: { ...draft.settings, mutationsEnabled: false } })} />
        Allow mutation fixtures</label>
      <label className="inline"><input type="checkbox" checked={draft.settings.latencyGateEnabled ?? false}
        onChange={event => setDraft({ ...draft, settings: { ...draft.settings, latencyGateEnabled: event.target.checked } })} />
        Gate on comparable read-only fixture latency</label>
      <label className="inline"><input type="checkbox" checked={draft.settings.diagnosisEnabled ?? false}
        onChange={event => setDraft({ ...draft, settings: { ...draft.settings, diagnosisEnabled: event.target.checked } })} />
        Allow advisory diagnosis using sanitized evidence</label>
      <div className="actions"><button className="primary" disabled={busy}>Save project</button>
        <button type="button" disabled={busy} onClick={() => setDraft(null)}>Cancel</button></div>
    </form>}
    {confirm && draft && <Modal title="Enable mutations" close={() => setConfirm(false)}>
      <p>Allow mutation fixtures only when capture and replay targets can be isolated and reset.</p>
      <button type="button" onClick={() => {
        setDraft({ ...draft, settings: { ...draft.settings, mutationsEnabled: true } }); setConfirm(false);
      }}>Confirm mutation opt-in</button>
    </Modal>}
    {projects.length ? <ul className="record-list panel">{projects.map((project) => <li key={project.id}>
      <div><strong>{project.name}</strong>
        {project.description && <p>{project.description}</p>}
        <small>{project.fixtureCount} active fixtures {project.currentApprovedBaselineId ? '· Approved baseline available' : '· No approved baseline'}</small>
        {project.latestVerdict && <p><Status value={project.latestVerdict} /></p>}
      </div>
      <div className="actions">{canManage && <button disabled={busy} onClick={() => void edit(project.id)}>Edit {project.name}</button>}
        <button onClick={() => openEnvironments(project.id)}>Environments<span className="sr-only"> for {project.name}</span></button></div>
    </li>)}</ul> : <p className="panel muted">Create a project to configure environments and fixtures.</p>}
  </>;
}
