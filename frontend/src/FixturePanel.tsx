import { useState, type FormEvent } from 'react';
import { Api, type Fixture, type FixtureInput, type Issue, type Revision } from './api';
import { Failure, Issues, useCollection } from './ui';

const initial = JSON.stringify({ name: '', request: { method: 'GET', path: '/health' } }, null, 2);
type Draft = { id?: string; etag?: string; source: string; key: string };
type History = { fixture: Fixture; items: Revision[]; selected?: Revision };

function revisionInput(revision: Revision): FixtureInput {
  const { name, request, schema, policy, mandatory } = revision;
  return { name, request, schema, policy, mandatory };
}

export function FixturePanel({ api, project, openImport, onChanged }: {
  api: Api; project: string; openImport: () => void; onChanged: () => void;
}) {
  const collection = '/projects/' + project + '/test-cases';
  const { items, error: listError, loading, refresh } = useCollection<Fixture>(api, collection);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [history, setHistory] = useState<History | null>(null);
  const [issues, setIssues] = useState<Issue[]>([]);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  async function run(work: () => Promise<void>) {
    setBusy(true);
    setError(null);
    setNotice('');
    setIssues([]);
    try {
      await work();
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  function edit(fixture: Fixture) {
    return run(async () => {
      const { data, etag } = await api.request<Fixture>('/test-cases/' + fixture.id);
      setDraft({ id: fixture.id, etag, source: JSON.stringify(revisionInput(data.currentRevision), null, 2),
        key: crypto.randomUUID() });
    });
  }

  function retire(fixture: Fixture) {
    if (!window.confirm('Retire ' + fixture.currentRevision.name + '? Its revision history will remain available.')) return;
    void run(async () => {
      const path = '/test-cases/' + fixture.id;
      const { etag } = await api.request<Fixture>(path);
      await api.request(path + '/retire', { method: 'POST', etag });
      if (draft?.id === fixture.id) setDraft(null);
      refresh();
      onChanged();
      setNotice('Fixture retired.');
    });
  }

  function save(event: FormEvent) {
    event.preventDefault();
    if (!draft || busy) return;
    void run(async () => {
      await api.request<Fixture>(draft.id ? '/test-cases/' + draft.id + '/revisions' : collection, {
        method: 'POST', rawJson: draft.source, etag: draft.etag, key: draft.key,
      });
      setDraft(null);
      setHistory(null);
      refresh();
      onChanged();
      setNotice(draft.id ? 'Revision saved.' : 'Fixture created.');
    });
  }

  function validate() {
    if (!draft) return;
    void run(async () => {
      const { data } = await api.request<{ normalized: FixtureInput | null; issues: Issue[] }>(collection + '/validate',
        { method: 'POST', rawJson: draft.source });
      setIssues(data.issues);
      if (data.normalized) setNotice('Fixture is valid.');
    });
  }

  return <>
    <div className="section-heading">
      <h1>Fixtures</h1>
      <div className="actions">
        <button disabled={busy} onClick={openImport}>Import JSON</button>
        <button className="primary" disabled={busy} onClick={() => {
          setDraft({ source: initial, key: crypto.randomUUID() }); setError(null); setNotice(''); setIssues([]);
        }}>New fixture</button>
      </div>
    </div>
    <Failure error={error || listError} />
    {notice && <p className="message" role="status">{notice}</p>}
    {draft && <form className="panel form" aria-label="Fixture editor" onSubmit={save}>
      <label>Fixture JSON<textarea className="code" autoFocus rows={12} disabled={busy} value={draft.source} onChange={(event) => {
        setDraft({ ...draft, source: event.target.value, key: crypto.randomUUID() });
        setIssues([]); setNotice('');
      }} /></label>
      {issues.length > 0 && <div role="alert" className="message error"><Issues issues={issues} /></div>}
      <div className="actions">
        <button type="button" disabled={busy} onClick={validate}>Validate fixture</button>
        <button className="primary" disabled={busy}>{draft.id ? 'Save revision' : 'Save fixture'}</button>
        <button type="button" disabled={busy} onClick={() => setDraft(null)}>Cancel</button>
      </div>
    </form>}
    {loading && <p role="status">Loading fixtures…</p>}
    {!loading && !items.length && !listError && <p className="panel muted">No fixtures in this project.</p>}
    {items.length > 0 && <ul className="record-list panel">{items.map((fixture) => <li key={fixture.id}>
      <div><strong>{fixture.currentRevision.name}</strong>
        <p><code>{fixture.currentRevision.request.method} {fixture.currentRevision.request.path}</code></p>
        <small>Revision {fixture.currentRevision.version} · {fixture.status === 'ACTIVE' ? 'Active' : 'Retired'}
          {' · '}{fixture.validation === 'VALID' ? 'Valid' : 'Invalid'}</small></div>
      <div className="actions">
        <button disabled={busy} onClick={() => void run(async () => {
          const versions = await api.list<Revision>('/test-cases/' + fixture.id + '/revisions');
          setHistory({ fixture, items: versions });
        })}>History<span className="sr-only"> for {fixture.currentRevision.name}</span></button>
        {fixture.status === 'ACTIVE' && <>
          <button disabled={busy} onClick={() => void edit(fixture)}>Edit {fixture.currentRevision.name}</button>
          <button disabled={busy} onClick={() => retire(fixture)}>Retire {fixture.currentRevision.name}</button>
        </>}
      </div>
    </li>)}</ul>}
    {history && <section className="panel form" aria-labelledby="history-heading">
      <div className="section-heading"><h2 id="history-heading">{history.fixture.currentRevision.name} revision history</h2>
        <button onClick={() => setHistory(null)} disabled={busy}>Close history</button></div>
      <div className="actions">{history.items.map((revision) => <button key={revision.id} disabled={busy}
        aria-pressed={history.selected?.id === revision.id} onClick={() => void run(async () => {
          const { data } = await api.request<Revision>('/test-cases/' + history.fixture.id + '/revisions/' + revision.id);
          setHistory({ ...history, selected: data });
        })}>Revision {revision.version}</button>)}</div>
      {history.selected && <pre tabIndex={0}>{JSON.stringify(revisionInput(history.selected), null, 2)}</pre>}
    </section>}
  </>;
}
