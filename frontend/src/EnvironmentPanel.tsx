import { useState, type FormEvent } from 'react';
import { Api, type Environment, type EnvironmentInput } from './api';
import { Failure, useCollection } from './ui';

type Draft = Omit<EnvironmentInput, 'allowedHosts' | 'secretRefs'> & {
  id?: string;
  etag?: string;
  hosts: string;
  secrets: string;
};

const initial: Draft = {
  alias: '', role: 'CANDIDATE', baseUrl: null, hosts: '', secrets: '', timeoutMs: null, concurrency: null,
};

export function EnvironmentPanel({ api, project }: { api: Api; project: string }) {
  const collection = '/projects/' + project + '/environments';
  const { items, error: listError, loading, refresh } = useCollection<Environment>(api, collection);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState('');

  async function manage(item: Environment, retire = false) {
    if (retire && !window.confirm('Retire ' + item.alias + '?')) return;
    setBusy(true);
    setError(null);
    setNotice('');
    try {
      const path = '/environments/' + item.id;
      const { data, etag } = await api.request<Environment>(path);
      if (retire) {
        await api.request<void>(path, { method: 'DELETE', etag });
        setDraft(null);
        setNotice('Environment retired.');
        refresh();
      } else {
        const { id, alias, role, baseUrl, allowedHosts, secretRefs, timeoutMs, concurrency } = data;
        setDraft({ id, etag, alias, role, baseUrl, timeoutMs, concurrency,
          hosts: allowedHosts.join(', '), secrets: secretRefs.join(', ') });
      }
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  async function save(event: FormEvent) {
    event.preventDefault();
    if (!draft || busy) return;
    const { id, etag, hosts, secrets, ...fields } = draft;
    const entries = (text: string) => text.split(/[\n,]/).map((entry) => entry.trim()).filter(Boolean);
    setBusy(true);
    setError(null);
    try {
      await api.request(id ? '/environments/' + id : collection, {
        method: id ? 'PATCH' : 'POST', etag,
        json: { ...fields, allowedHosts: entries(hosts), secretRefs: entries(secrets) },
      });
      setDraft(null);
      setNotice(id ? 'Environment updated.' : 'Environment created.');
      refresh();
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <>
    <div className="section-heading">
      <h1>Environments</h1>
      <button className="primary" disabled={busy} onClick={() => { setDraft(initial); setError(null); setNotice(''); }}>
        New environment
      </button>
    </div>
    <Failure error={error || listError} />
    {notice && <p role="status" className="message">{notice}</p>}
    {draft && <form className="panel form" aria-label="Environment settings" onSubmit={save}>
      <div className="field-grid">
        <label>Alias<input autoFocus required value={draft.alias}
          onChange={(event) => setDraft({ ...draft, alias: event.target.value })} /></label>
        <label>Role<select aria-label="Role" value={draft.role} onChange={(event) => setDraft({ ...draft,
          role: event.target.value === 'KNOWN_GOOD' ? 'KNOWN_GOOD' : 'CANDIDATE' })}>
          <option value="CANDIDATE">Candidate</option><option value="KNOWN_GOOD">Known good</option>
        </select></label>
        <label>Base URL<input type="url" value={draft.baseUrl ?? ''} placeholder="http://localhost:8081"
          onChange={(event) => setDraft({ ...draft, baseUrl: event.target.value || null })} /></label>
        <label>Allowed hosts<input required value={draft.hosts} placeholder="localhost, api.test"
          onChange={(event) => setDraft({ ...draft, hosts: event.target.value })} /></label>
        <label>Secret reference names<input value={draft.secrets} placeholder="CATALOG_READ_AUTH"
          onChange={(event) => setDraft({ ...draft, secrets: event.target.value })} /></label>
        <label>Timeout override (ms)<input type="number" min="1" value={draft.timeoutMs ?? ''}
          onChange={(event) => setDraft({ ...draft, timeoutMs: event.target.value ? Number(event.target.value) : null })} /></label>
        <label>Concurrency override<input type="number" min="1" max="10" value={draft.concurrency ?? ''}
          onChange={(event) => setDraft({ ...draft, concurrency: event.target.value ? Number(event.target.value) : null })} /></label>
      </div>
      <div className="actions"><button className="primary" disabled={busy}>Save environment</button>
        <button type="button" disabled={busy} onClick={() => setDraft(null)}>Cancel</button></div>
    </form>}
    {loading && <p role="status">Loading environments…</p>}
    {!loading && !items.length && !listError && <p className="panel muted">No environments in this project.</p>}
    {items.length > 0 && <ul className="record-list panel">{items.map((item) => <li key={item.id}>
      <div><strong>{item.alias}</strong><p>{item.role === 'KNOWN_GOOD' ? 'Known good' : 'Candidate'} · Revision {item.version}
        {item.retiredAt ? ' · Retired' : ''}</p></div>
      {!item.retiredAt && <div className="actions">
        <button disabled={busy} onClick={() => void manage(item)}>Edit {item.alias}</button>
        <button disabled={busy} onClick={() => void manage(item, true)}>Retire {item.alias}</button>
      </div>}
    </li>)}</ul>}
  </>;
}
