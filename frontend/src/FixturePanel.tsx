import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Api, ApiError, type Fixture, type FixtureInput, type Issue, type Revision } from './api';
import { changePage, filters, type Navigation } from './navigation';
import { Failure, focusField, Issues, Loading, Modal, Pager, Retry, Status, usePage, useResource, useWrite } from './ui';

const methods = ['GET', 'HEAD', 'OPTIONS', 'POST', 'PUT', 'PATCH', 'DELETE'];
const initial: FixtureInput = { name: '', request: { method: 'GET', path: '/health' }, mandatory: true };
type Draft = { id?: string; etag?: string; source: string; initial: string };

function revisionInput(revision: Revision): FixtureInput {
  const { name, request, schema, policy, mandatory } = revision;
  return { name, request, schema, policy, mandatory };
}

function Editor({ source, issues, onChange }: { source: string; issues: Issue[]; onChange: (value: string) => void }) {
  const invalid = (path: string) => {
    const found = issues.some(issue => path === '/' || issue.path === path || issue.path.startsWith(path + '/'));
    return { 'aria-invalid': found || undefined, 'aria-describedby': found ? 'fixture-issues' : undefined };
  };
  const [raw, setRaw] = useState(false);
  let parsed: FixtureInput;
  try {
    parsed = JSON.parse(source);
    if (!parsed || typeof parsed !== 'object' || !parsed.request || typeof parsed.request !== 'object') throw new Error();
  } catch { parsed = initial; }
  // Keep section text locally, including incomplete JSON, while building a valid structured draft.
  const [sections, setSections] = useState<Record<string, string>>(() => Object.fromEntries(Object.entries({
    query: parsed.request.query, headers: parsed.request.headers, body: parsed.request.body, schema: parsed.schema, policy: parsed.policy,
  }).map(([key, value]) => [key, value === undefined ? '' : JSON.stringify(value, null, 2)])));

  function setSection(key: string, text: string) {
    setSections({ ...sections, [key]: text });
    const fields = { ...parsed, request: { ...parsed.request } };
    // Preserve malformed text until the input is fixed. Native validity stops submission of such a section.
    if (!text.trim()) {
      if (key === 'schema' || key === 'policy') delete fields[key];
      else delete fields.request[key as 'query' | 'headers' | 'body'];
    } else {
      try {
        if (key === 'schema' || key === 'policy') fields[key] = JSON.parse(text);
        else fields.request[key as 'query' | 'headers' | 'body'] = JSON.parse(text);
      } catch {
        // Preserve the user's section text and mark the draft dirty without changing the last valid JSON.
        onChange(source.endsWith('\n') ? source.trimEnd() : source + '\n');
        return;
      }
    }
    onChange(JSON.stringify(fields, null, 2));
  }

  const update = (input: FixtureInput) => onChange(JSON.stringify(input, null, 2));
  return <>
    <div className="actions"><button type="button" onClick={() => setRaw(!raw)} aria-pressed={raw}>Fixture JSON editor</button></div>
    {raw ? <label>Fixture JSON<textarea className="code" data-field="/" {...invalid('/')} required rows={12} value={source}
      onChange={event => {
        const value = event.target.value;
        onChange(value);
        try {
          const input = JSON.parse(value) as FixtureInput;
          const fields = { schema: input.schema, policy: input.policy, ...input.request };
          setSections(Object.fromEntries(['query','headers','body','schema','policy'].map(key => {
            const field = fields[key as keyof typeof fields];
            return [key, field === undefined ? '' : JSON.stringify(field, null, 2)];
          })));
        } catch { /* Let API validation report the malformed raw JSON. */ }
      }} /></label> : <>
      <div className="field-grid">
        <label>Fixture name<input data-field="/name" {...invalid('/name')} required value={parsed.name}
          onChange={event => update({ ...parsed, name: event.target.value })} /></label>
        <label>HTTP method<select data-field="/request/method" {...invalid('/request/method')} value={parsed.request.method ?? 'GET'}
          onChange={event => update({ ...parsed, request: { ...parsed.request, method: event.target.value } })}>
          {methods.map(method => <option key={method}>{method}</option>)}
        </select></label>
        <label>Relative path<input data-field="/request/path" {...invalid('/request/path')} required className="code" value={parsed.request.path}
          onChange={event => update({ ...parsed, request: { ...parsed.request, path: event.target.value } })} /></label>
      </div>
      <label className="inline"><input type="checkbox" checked={parsed.mandatory ?? true}
        onChange={event => update({ ...parsed, mandatory: event.target.checked })} />Mandatory case</label>
      <p className="muted">Use agent-local secret references in request headers. Comparison policy fields include ignored paths,
        array overrides, numeric tolerance and value severity.</p>
      {Object.entries({ query: 'Query pairs', headers: 'Request headers', body: 'Request body',
        schema: 'Response JSON Schema', policy: 'Comparison policy' }).map(([key, label]) =>
        <label key={key}>{label} (JSON)<textarea className="code" data-field={key === 'schema' || key === 'policy' ? '/' + key : '/request/' + key}
          {...invalid(key === 'schema' || key === 'policy' ? '/' + key : '/request/' + key)}
          value={sections[key] ?? ''} rows={2} onChange={event => {
            try { if (event.target.value.trim()) JSON.parse(event.target.value); event.target.setCustomValidity(''); }
            catch { event.target.setCustomValidity('Enter valid JSON for ' + label.toLowerCase() + '.'); }
            setSection(key, event.target.value);
          }} /></label>)}
    </>}
  </>;
}

export function FixturePanel({ api, project, nav, openImport, onChanged }: {
  api: Api; project: string; nav: Navigation; openImport: () => void; onChanged: () => void;
}) {
  const collection = '/projects/' + project + '/test-cases';
  const applied = filters(nav.params,['q','method','validation']);
  if (nav.params.get('fixtureStatus')) applied.set('status', nav.params.get('fixtureStatus')!);
  const page = usePage<Fixture>(api, collection + '?' + applied, nav, 'fixtureCursor');
  const currentSearch = nav.params.get('q') ?? '';
  const [search, setSearch] = useState(currentSearch);
  useEffect(() => setSearch(currentSearch), [currentSearch]);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [editorId, setEditorId] = useState(0);
  const [history, setHistory] = useState<Fixture>();
  const [chosen, setChosen] = useState<Revision>();
  const [retire, setRetire] = useState<Fixture>();
  const [discard, setDiscard] = useState(false);
  const [issues, setIssues] = useState<Issue[]>([]);
  const action = useWrite();
  const editor = useRef<HTMLFormElement>(null);
  const pendingFocus = useRef<string | null>(null);
  useEffect(() => {
    // Server validation returns while the fieldset is disabled. Focus the input once editing is restored.
    if (!action.busy && editor.current && pendingFocus.current !== null) {
      focusField(editor.current, pendingFocus.current);
      pendingFocus.current = null;
    }
  }, [action.busy]);
  const editRequest = nav.params.get('editFixture');
  const requested = useResource<Fixture>(api, editRequest ? '/test-cases/' + editRequest : null);
  const versions = usePage<Revision>(api, history ? '/test-cases/' + history.id + '/revisions' : null, nav, 'revisionCursor');
  const dirty = draft && draft.initial !== draft.source;
  useEffect(() => {
    if (!dirty) return;
    const unload = (event: BeforeUnloadEvent) => { event.preventDefault(); };
    const navigate = (event: Event) => {
      if (!window.confirm('Discard unsaved fixture changes?')) event.preventDefault();
    };
    window.addEventListener('beforeunload', unload);
    window.addEventListener('invariant:navigate', navigate);
    return () => {
      window.removeEventListener('beforeunload', unload);
      window.removeEventListener('invariant:navigate', navigate);
    };
  }, [dirty]);

  function start(input: FixtureInput, identity?: { id: string; etag?: string }) {
    const source = JSON.stringify(input, null, 2);
    setDraft({ ...identity, source, initial: source });
    setEditorId(value => value + 1);
    setIssues([]);
  }
  useEffect(() => {
    if (requested.data && requested.data.status === 'ACTIVE') {
      start(revisionInput(requested.data.currentRevision), { id: requested.data.id, etag: requested.etag });
    }
  }, [requested.data, requested.etag]);

  function edit(fixture: Fixture) {
    return action.run(async () => {
      const { data, etag } = await api.request<Fixture>('/test-cases/' + fixture.id);
      start(revisionInput(data.currentRevision), { id: fixture.id, etag });
    });
  }

  function submit(event: FormEvent<HTMLFormElement>, validate: boolean) {
    event.preventDefault();
    const form = event.currentTarget;
    if (!draft || !form.reportValidity()) return;
    void action.run(async () => {
      try {
        const { data } = await api.request<{ normalized: FixtureInput | null; issues: Issue[] }>(
          collection + '/validate', { method: 'POST', rawJson: draft.source });
        setIssues(data.issues);
        if (!data.normalized) {
          pendingFocus.current = data.issues[0]?.path ?? '';
          return;
        }
        if (validate) { action.setNotice('Fixture is valid.'); return; }
        await api.request<Fixture>(draft.id ? '/test-cases/' + draft.id + '/revisions' : collection, {
          method: 'POST', rawJson: draft.source, etag: draft.etag, key: action.key([draft.id, draft.source]),
        });
        setDraft(null);
        page.refresh();
        onChanged();
        action.setNotice(draft.id ? 'Revision saved.' : 'Fixture created.');
      } catch (problem) {
        pendingFocus.current = problem instanceof ApiError ? problem.details[0]?.path ?? '' : '';
        if (problem instanceof ApiError) setIssues(problem.details);
        throw problem;
      }
    });
  }

  return <>
    <div className="section-heading"><h1>Test cases</h1><div className="actions">
      <button disabled={action.busy} onClick={openImport}>Import JSON</button>
      <button className="primary" disabled={!!draft || action.busy} onClick={() => start(initial)}>New fixture</button>
    </div></div>
    <Failure error={action.error} /><Retry error={requested.error} retry={requested.refresh} />
    {action.notice && <p role="status" className="message">{action.notice}</p>}
    {draft ? <form ref={editor} className="panel form" aria-label="Fixture editor" onSubmit={event => {
      const button = (event.nativeEvent as SubmitEvent).submitter;
      submit(event, button instanceof HTMLButtonElement && button.value === 'validate');
    }}>
      <fieldset disabled={action.busy}><legend>{draft.id ? 'Edit fixture revision' : 'New fixture'}</legend>
        <Editor key={editorId} source={draft.source} issues={issues} onChange={source => { setDraft({ ...draft, source }); setIssues([]); }} />
      </fieldset>
      {issues.length > 0 && <div id="fixture-issues" role="alert" className="message error"><Issues issues={issues} /></div>}
      <div className="actions">
        <button className="primary" disabled={action.busy}>{draft.id ? 'Save revision' : 'Save fixture'}</button>
        <button type="submit" value="validate" disabled={action.busy}>Validate fixture</button>
        <button type="button" disabled={action.busy} onClick={() => dirty ? setDiscard(true) : setDraft(null)}>Cancel</button>
      </div>
    </form> : <form className="panel form" onSubmit={event => {
      event.preventDefault(); nav.go({ q: search.trim(), fixtureCursor: null, fixtureCursorBack: null });
    }}>
      <div className="field-grid">
        <label>Search name or path<input value={search} onChange={event => setSearch(event.target.value)} /></label>
        {Object.entries({ method: methods, validation: ['VALID','INVALID'], fixtureStatus: ['ACTIVE','RETIRED'] }).map(([key, options]) =>
          <label key={key}>{key === 'fixtureStatus' ? 'Status' : key === 'method' ? 'Method' : 'Validation'}
            <select value={nav.params.get(key) ?? ''} onChange={event => nav.go({ [key]: event.target.value,
              fixtureCursor: null, fixtureCursorBack: null })}>
              <option value="">All</option>{options.map(option => <option key={option}>{option}</option>)}</select></label>)}
      </div>
      <div className="actions"><button>Search fixtures</button>{applied.size > 0 && <button type="button" onClick={() => {
        setSearch(''); nav.go({ q: null, method: null, validation: null, fixtureStatus: null, fixtureCursor: null, fixtureCursorBack: null });
      }}>Clear filters</button>}</div>
    </form>}
    <Retry error={page.error} retry={page.refresh} first={page.controls.first} />
    {!page.data && !page.error && <Loading label="Loading fixtures…" />}
    {page.data && !page.items.length && <p className="panel muted">{applied.size ? 'No fixtures match these filters.' : 'No fixtures in this project.'}</p>}
    {!!page.items.length && <ul className="record-list panel">{page.items.map(fixture => <li key={fixture.id}>
      <div><strong>{fixture.currentRevision.name}</strong>
        <p><code>{fixture.currentRevision.request.method} {fixture.currentRevision.request.path}</code></p>
        <small>Revision {fixture.currentRevision.version} · {fixture.approvedBaselineIds?.length ? 'Approved coverage' : 'Awaiting capture'}</small>
        <p><Status value={fixture.status} /> <Status value={fixture.validation} /></p></div>
      <div className="actions">
        <button disabled={action.busy || !!draft} onClick={() => {
          nav.go({ revisionCursor: null, revisionCursorBack: null }, true); setChosen(undefined); setHistory(fixture);
        }}>History<span className="sr-only"> for {fixture.currentRevision.name}</span></button>
        <button disabled={action.busy || !!draft} onClick={() => start({
          ...revisionInput(fixture.currentRevision), name: fixture.currentRevision.name + ' copy',
        })}>Duplicate<span className="sr-only"> {fixture.currentRevision.name}</span></button>
        {fixture.status === 'ACTIVE' && <>
          <button disabled={action.busy || !!draft} onClick={() => void edit(fixture)}>Edit {fixture.currentRevision.name}</button>
          <button disabled={action.busy || !!draft} onClick={() => setRetire(fixture)}>Retire {fixture.currentRevision.name}</button>
        </>}
      </div>
    </li>)}</ul>}
    <Pager {...page.controls} />
    {history && <Modal title={history.currentRevision.name + ' revision history'} close={() => setHistory(undefined)}>
      <Retry error={versions.error} retry={versions.refresh} first={versions.controls.first} />
      {history.approvedBaselineIds?.map(id => <p key={id}><button onClick={() => {
        setHistory(undefined); nav.go(changePage('baseline', { baseline: id }));
      }}>Approved baseline {id.slice(0, 8)}</button></p>)}
      <div className="actions">{versions.items.map(revision => <button key={revision.id}
        aria-pressed={chosen?.id === revision.id} onClick={() => setChosen(revision)}>Revision {revision.version}</button>)}</div>
      <Pager {...versions.controls} />
      {chosen && <pre tabIndex={0}>{JSON.stringify(revisionInput(chosen), null, 2)}</pre>}
    </Modal>}
    {discard && <Modal title="Discard fixture edits?" close={() => setDiscard(false)}>
      <p>Discard all unsaved changes to this fixture.</p>
      <button className="primary" onClick={() => { setDraft(null); setDiscard(false); }}>Discard changes</button>
    </Modal>}
    {retire && <Modal title="Retire fixture" busy={action.busy} close={() => setRetire(undefined)}>
      <Failure error={action.error} /><p>Retire {retire.currentRevision.name}? Existing baselines keep the pinned revision.</p>
      <button disabled={action.busy} onClick={() => void action.run(async () => {
        const path = '/test-cases/' + retire.id;
        const { etag } = await api.request<Fixture>(path);
        await api.request(path + '/retire', { method: 'POST', etag });
        setRetire(undefined); page.refresh(); onChanged(); action.setNotice('Fixture retired.');
      })}>Confirm fixture retirement</button>
    </Modal>}
  </>;
}
