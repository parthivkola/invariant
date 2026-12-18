import { useEffect, useState, type FormEvent } from 'react';
import { Api } from './api';
import type { Finding, Observation, Result, Review } from './execution';
import { changePage, type Navigation } from './navigation';
import { Failure, formatTime, Link, Loading, Modal, Pager, Retry, Status, usePage, useResource, useWrite, TestbedDetails } from './ui';

const dispositions = {
  REJECT_UNINTENDED_REGRESSION: 'Reject unintended regression',
  ACCEPT_INTENTIONAL_CHANGE: 'Accept intentional change',
  IGNORE_DOCUMENTED_DIFFERENCE: 'Ignore documented difference',
  INVESTIGATE: 'Investigate',
};

export function CaseList({ api, nav, run, live = false, baseline, archived = false }: {
  api: Api; nav: Navigation; run: string; live?: boolean; baseline?: string; archived?: boolean;
}) {
  const cursor = baseline ? 'captureCursor' : 'caseCursor';
  const severity = baseline ? '' : nav.params.get('severity') ?? '';
  const path = archived && baseline ? '/baselines/' + baseline + '/results' : '/runs/' + run + '/results';
  const page = usePage<Result>(api, path + (severity ? '?severity=' + encodeURIComponent(severity) : ''),
    nav, cursor, live ? 2000 : 0);
  return <section className="section-stack">
    <div className="section-heading"><h2>{baseline ? 'Captured cases' : 'Case results'}</h2>
      {!baseline && <label>Finding severity<select aria-label="Finding severity" value={severity} onChange={event => nav.go({
        severity: event.target.value, [cursor]: null, [cursor + 'Back']: null,
      })}><option value="">All severities</option>
        {['BREAKING', 'WARNING', 'INFO', 'INCONCLUSIVE'].map(value => <option key={value}>{value}</option>)}
      </select></label>}
    </div>
    <Retry error={page.error} retry={page.refresh} first={page.controls.first} />
    {!page.data && !page.error && <Loading label="Loading cases…" />}
    {page.data && !page.items.length && <p className="panel muted">{severity ? 'No cases match this severity.' : 'No cases are available.'}</p>}
    {!!page.items.length && <ul className="panel record-list">{page.items.map(result => <li key={result.id} data-selected={nav.params.get('selectedCase') === result.id || undefined}>
      <div><strong><Link nav={nav} to={changePage('case', { run, result: result.id, baseline, snapshot: archived ? 'yes' : null })}>
        {result.name}</Link></strong>
        <p>{result.mandatory ? 'Mandatory' : 'Optional'} · {result.findings.length} findings
          {' · '}{result.evidenceState.toLowerCase()} evidence</p>
        {result.findings[0] && <Link nav={nav} to={changePage('case', {
          run, result: result.id, baseline, finding: result.findings[0].id, snapshot: archived ? 'yes' : null,
        })}><code>{result.findings[0].finding.pointer || '/'}</code></Link>}
      </div>
      <div className="actions"><Status value={result.state} />
        {result.verdict && <Status value={result.verdict} />}</div>
    </li>)}</ul>}
    <Pager {...page.controls} />
  </section>;
}

export function Reviews({ api, nav, path, context, target }: {
  api: Api; nav: Navigation; path: string; context: string; target?: Result;
}) {
  const items = usePage<Review>(api, path, nav, 'reviewCursor');
  const [disposition, setDisposition] = useState<keyof typeof dispositions>('INVESTIGATE');
  const [rationale, setRationale] = useState('');
  const [findingId, setFindingId] = useState(nav.params.get('reviewFinding') ?? '');
  const [last, setLast] = useState<keyof typeof dispositions>();
  const action = useWrite();
  function record(event: FormEvent) {
    event.preventDefault();
    const payload = { disposition, rationale: rationale.trim(), ...(findingId && target ? { findingId } : {}) };
    void action.run(async () => {
      await api.request(path, { method: 'POST', json: payload, key: action.key(payload) });
      setLast(disposition);
      setRationale('');
      action.setNotice('Review decision recorded.');
      if (items.controls.first) items.controls.first();
      else items.refresh();
    });
  }
  return <section className="panel section-stack">
    <div className="section-heading"><h2>Review decisions</h2></div>
    <form className="form" onSubmit={record}>
      <p className="muted">Record a decision for {context}. Approval and replay verdicts stay pinned.</p>
      <Failure error={action.error} />
      <div className="field-grid"><label>Disposition<select value={disposition}
        onChange={event => setDisposition(event.target.value as keyof typeof dispositions)}>
        {Object.entries(dispositions).map(([id, label]) => <option key={id} value={id}>{label}</option>)}</select></label>
        {!!target?.findings.length && <label>Finding<select value={findingId} onChange={event => setFindingId(event.target.value)}>
          <option value="">Entire case</option>
          {target.findings.map(item => <option key={item.id} value={item.id}>{item.finding.ruleId} · {item.finding.pointer || '/'}</option>)}
        </select></label>}
      </div>
      <label>Review rationale<textarea required rows={2} value={rationale} onChange={event => setRationale(event.target.value)} /></label>
      <div className="actions"><button disabled={action.busy || !rationale.trim()}>Record decision</button></div>
    </form>
    {action.notice && <p className="message" role="status">{action.notice}</p>}
    {last === 'ACCEPT_INTENTIONAL_CHANGE' && target && <Link nav={nav} to={changePage('capture')}>Capture the intentional change</Link>}
    {last === 'IGNORE_DOCUMENTED_DIFFERENCE' && target &&
      <Link nav={nav} to={changePage('fixtures', { editFixture: target.testCaseId })}>Edit fixture policy</Link>}
    {last === 'REJECT_UNINTENDED_REGRESSION' && target?.baselineId &&
      <Link nav={nav} to={changePage('baseline', { baseline: target.baselineId })}>Return to baseline</Link>}
    {last === 'INVESTIGATE' && target?.findings.length !== undefined && target.findings.length > 0 &&
      <Link nav={nav} to={{ finding: findingId || target.findings[0].id }}>Inspect finding evidence</Link>}
    <Retry error={items.error} retry={items.refresh} first={items.controls.first} />
    {!items.data && !items.error && <Loading label="Loading review history…" />}
    {items.data && !items.items.length && <p className="muted">No decisions recorded.</p>}
    {!!items.items.length && <ul className="record-list">{items.items.map(item => <li key={item.id}><div>
      <strong>{dispositions[item.disposition as keyof typeof dispositions] ?? item.disposition}</strong>
      <p>{item.rationale}</p><small>{item.reviewerId} · {formatTime(item.createdAt)}</small>
      <details><summary>Affected revisions</summary><dl className="metadata">{Object.entries({
        Baseline: item.baselineId, Run: item.runId, Fixture: item.fixtureRevisionId,
        'Comparison policy': item.comparisonPolicyRevisionId, 'Redaction policy': item.redactionPolicyRevisionId,
        Finding: item.findingId,
      }).filter(([, id]) => id).map(([label, id]) =>
        <div key={label}><dt>{label}</dt><dd><code>{id}</code></dd></div>)}</dl></details>
    </div></li>)}</ul>}
    <Pager {...items.controls} />
  </section>;
}

export function ObservationPanel({ observation, title, unavailable }: {
  observation?: Observation; title: string; unavailable: string;
}) {
  return <section className="panel section-stack">
    <h2>{title}</h2>
    {!observation ? <p className="muted">{unavailable}</p> : <>
      <dl className="metadata">
        <div><dt>HTTP status</dt><dd><code>{observation.status}</code></dd></div>
        <div><dt>Body</dt><dd><Status value={observation.bodyState} /></dd></div>
        <div><dt>Elapsed</dt><dd><code>{observation.elapsedMs} ms</code></dd></div>
      </dl>
      <details><summary>Selected headers</summary>
        <pre tabIndex={0}>{JSON.stringify(observation.headers, null, 2)}</pre></details>
      {!!observation.redactedPaths?.length && <p>Redacted paths {observation.redactedPaths.map(path =>
        <code className="inline-code" key={path}>{path || '/'}</code>)}</p>}
      {!!observation.redactedHeaders?.length && <p>Redacted headers {observation.redactedHeaders.join(', ')}</p>}
      {observation.bodyState === 'JSON' && <pre aria-label={title + ' JSON'} tabIndex={0}>
        {JSON.stringify(observation.body, null, 2)}</pre>}
    </>}
  </section>;
}

type Change = { pointer: string; before: unknown; after: unknown; masked?: boolean };
export function compareJson(previous: unknown, next: unknown, masked: string[]) {
  const changes: Change[] = [];
  // Walk object fields in sorted order and escape tokens so each displayed address is a JSON Pointer.
  function walk(before: unknown, after: unknown, pointer: string) {
    if (changes.length >= 200) return;
    if (masked.includes(pointer)) {
      changes.push({ pointer, before: undefined, after: undefined, masked: true });
      return;
    }
    if (before === after) return;
    if (before !== null && after !== null && typeof before === 'object' && typeof after === 'object'
        && Array.isArray(before) === Array.isArray(after)) {
      const first = before as Record<string, unknown>;
      const second = after as Record<string, unknown>;
      const keys = Array.isArray(before) && Array.isArray(after)
        ? Array.from({ length: Math.min(200, Math.max(before.length, after.length)) }, (_, i) => String(i))
        : [...new Set([...Object.keys(first), ...Object.keys(second)])].sort();
      keys.forEach(key => walk(Object.hasOwn(first,key) ? first[key] : undefined, Object.hasOwn(second,key) ? second[key] : undefined,
        pointer + '/' + key.replaceAll('~', '~0').replaceAll('/', '~1')));
    } else {
      changes.push({ pointer, before, after });
    }
  }
  walk(previous, next, '');
  return changes;
}

export function JsonChanges({ reference, actual }: { reference?: Observation; actual?: Observation }) {
  const [layout, setLayout] = useState<'unified' | 'split'>();
  if (reference?.bodyState !== 'JSON' || actual?.bodyState !== 'JSON') return null;
  const changes = compareJson(reference.body, actual.body, [...(reference.redactedPaths ?? []), ...(actual.redactedPaths ?? [])]);
  return <section className="panel section-stack">
    <div className="section-heading"><h2>JSON diff</h2>
      {!!changes.length && <div className="actions"><button aria-pressed={layout === 'unified'}
        onClick={() => setLayout('unified')}>Unified</button>
        <button aria-pressed={layout === 'split'} onClick={() => setLayout('split')}>Side by side</button></div>}
    </div>
    {!changes.length ? <p className="muted">No JSON differences in the retained responses.</p>
      : <ul className="diff-list" data-layout={layout ?? 'auto'}>{changes.map(row => <li key={row.pointer}>
        <code>{row.pointer || '/'}</code>
        {row.masked ? <p className="muted">Redacted evidence</p> : <div className="diff-values">
          <div className="before" data-present={row.before !== undefined}><span>Reference</span><pre>{row.before === undefined ? 'Absent' : JSON.stringify(row.before, null, 2)}</pre></div>
          <div className="after" data-present={row.after !== undefined}><span>Observed</span><pre>{row.after === undefined ? 'Absent' : JSON.stringify(row.after, null, 2)}</pre></div>
        </div>}
      </li>)}</ul>}
    {changes.length >= 200 && <p className="muted">Showing up to 200 differences. The observations below contain the full retained JSON.</p>}
  </section>;
}

function EvidenceDrawer({ finding, result, close }: { finding: Finding; result: Result; close: () => void }) {
  const view = finding.finding;
  return <Modal title="Finding evidence" drawer close={close}>
    <section className="section-stack">
      <div className="actions"><Status value={view.severity} /><code>{view.ruleId}</code></div>
      <p>{view.reason}</p>
      <dl className="metadata"><div><dt>JSON Pointer</dt><dd><code>{view.pointer || '/'}</code></dd></div>
        <div><dt>Evidence state</dt><dd><Status value={result.evidenceState} /></dd></div></dl>
      <div className="diff-values evidence-values">
        <div><h3>Expected</h3><pre tabIndex={0}>{view.expected === undefined ? 'Unavailable' : JSON.stringify(view.expected, null, 2)}</pre></div>
        <div><h3>Actual</h3><pre tabIndex={0}>{view.actual === undefined ? 'Unavailable' : JSON.stringify(view.actual, null, 2)}</pre></div>
      </div>
    </section>
  </Modal>;
}

type Diagnosis = {
  status: string;
  reasonCode?: string;
  output?: { suspectedCause: string; confidence: string; evidenceIds: string[]; suggestedChecks: string[] };
};

function DiagnosisPanel({ api, nav, id }: { api: Api; nav: Navigation; id: string }) {
  const path = '/results/' + id + '/diagnosis';
  const [poll, setPoll] = useState(0);
  const [generation, setGeneration] = useState(0);
  const diagnosis = useResource<Diagnosis>(api, path, poll);
  const action = useWrite();
  const current = diagnosis.data;
  const pending = current?.status === 'QUEUED' || current?.status === 'RUNNING';
  useEffect(() => { setPoll(pending ? 1500 : 0); }, [pending]);
  const citation = nav.params.get('evidence');
  const evidence = useResource<{ source: string; state: string; content?: unknown }>(
    api, citation ? '/results/' + id + '/evidence/' + encodeURIComponent(citation) : null);
  return <section className="panel section-stack"><h2>Advisory diagnosis</h2>
    <Retry error={diagnosis.error} retry={diagnosis.refresh} />
    <Failure error={action.error} />
    {current && <>
      <p><Status value={current.status} /> {current.reasonCode?.toLowerCase().replaceAll('_', ' ')}</p>
      {current.output && <>
        <p>{current.output.suspectedCause.toLowerCase().replaceAll('_', ' ')} · {current.output.confidence.toLowerCase()} confidence</p>
        <ul>{current.output.evidenceIds.map((item, index) => <li key={item}>
          <Link nav={nav} to={{ evidence: item }}>Open cited evidence {index + 1}</Link>
        </li>)}</ul>
        {current.output.suggestedChecks.map(check => <p key={check}>{check}</p>)}
      </>}
      {current.status !== 'DISABLED' && !pending && <button type="button" disabled={action.busy}
        onClick={() => void action.run(async () => {
          await api.request(path, { method: 'POST', key: action.key([id, generation]) });
          setGeneration(value => value + 1);
          diagnosis.refresh();
        })}>{current.status === 'NOT_REQUESTED' ? 'Request diagnosis' : 'Retry diagnosis'}</button>}
    </>}
    {citation && <Modal title="Cited evidence" drawer close={() => nav.go({ evidence: null }, true)}>
      <Retry error={evidence.error} retry={evidence.refresh} />
      {evidence.data && <><p>{evidence.data.source} · <Status value={evidence.data.state} /></p>
        {evidence.data.content !== undefined && <pre tabIndex={0}>{JSON.stringify(evidence.data.content, null, 2)}</pre>}</>}
    </Modal>}
  </section>;
}

export function CaseDetail({ api, nav, id }: { api: Api; nav: Navigation; id: string }) {
  const baselineId = nav.params.get('baseline');
  const snapshot = nav.params.get('snapshot') === 'yes' && baselineId;
  const [settled, setSettled] = useState(false);
  const [showPreview, setShowPreview] = useState(false);
  const resource = useResource<Result>(api, snapshot ? '/baselines/' + baselineId + '/results/' + id : '/results/' + id,
    snapshot || settled ? 0 : 2000);
  const result = resource.data;
  useEffect(() => { if (result && result.state !== 'PENDING') setSettled(true); }, [result]);
  const baseline = useResource<import('./execution').Baseline>(api, baselineId ? '/baselines/' + baselineId : null);
  const previous = baseline.data?.previousBaselineId;
  const previousCase = useResource<Result>(api, previous && result
    ? '/baselines/' + previous + '/fixtures/' + result.testCaseId + '/result' : null);
  const finding = result?.findings.find(item => item.id === nav.params.get('finding'));
  const reference = result?.baselineObservation ?? previousCase.data?.runObservation;
  const back = baselineId ? changePage('baseline', { baseline: baselineId }) : changePage('run', { run: result?.runId ?? nav.params.get('run'), selectedCase: id });
  if (!result) return <><h1>Case details</h1><Link nav={nav} to={back}>Back to results</Link>
    <Retry error={resource.error} retry={resource.refresh} />{!resource.error && <Loading label="Loading case…" />}</>;
  const unavailable = result.evidenceState === 'EXPIRED' ? 'The evidence retention window has expired.' : 'No usable observation was recorded.';
  return <>
    <div className="breadcrumbs"><Link nav={nav} to={back}>{baselineId ? 'Baseline review' : 'Run results'}</Link></div>
    <div className="section-heading"><h1>{result.name}</h1><div className="actions">
      <Status value={result.state} />{result.verdict && <Status value={result.verdict} />}</div></div>
    <section className="panel section-stack">
      <h2>Findings</h2>
      {!result.findings.length && <p className="muted">{result.evidenceState === 'AVAILABLE' && result.evidenceComplete
        ? 'No findings.' : unavailable}</p>}
      <ul className="record-list">{result.findings.map(item => <li key={item.id}>
        <div><Status value={item.finding.severity} /> <code>{item.finding.pointer || '/'}</code>
          <p>{item.finding.reason}</p></div>
        <Link nav={nav} to={{ finding: item.id }} className="button">View evidence</Link>
      </li>)}</ul>
      {result.evidenceIssues?.map(issue => <p key={issue.code + issue.path}>
        <code>{issue.path || '/'}</code> {issue.code.replaceAll('_', ' ')}</p>)}
      {!baselineId && result.state !== 'PENDING' && result.baselineObservation && result.runObservation &&
        <button type="button" onClick={() => setShowPreview(true)}>Preview draft policy</button>}
    </section>
    {showPreview && <PolicyPreview api={api} result={result} close={() => setShowPreview(false)} />}
    {result.latency?.candidateMedianMs !== undefined && <section className="panel section-stack">
      <h2>Repeated latency</h2><Status value={result.latency.status} />
      <dl className="metadata">
        <div><dt>Observed median</dt><dd>{result.latency.candidateMedianMs} ms</dd></div>
        <div><dt>Observed p95 (exploratory)</dt><dd>{result.latency.candidateP95Ms} ms · {result.latency.candidateSampleCount} samples</dd></div>
        {result.latency.baselineMedianMs !== undefined && <div><dt>Reference median</dt>
          <dd>{result.latency.baselineMedianMs} ms · {result.latency.baselineSampleCount} samples</dd></div>}
      </dl>
    </section>}
    {!baselineId && (result.verdict === 'FAIL' || result.verdict === 'ERROR') && <DiagnosisPanel api={api} nav={nav} id={id} />}
    {previousCase.error && previousCase.error instanceof Error &&
      <p className="muted">The preceding baseline has no available snapshot for this fixture.</p>}
    <JsonChanges reference={reference} actual={result.runObservation} />
    <div className="split-grid">
      {(reference || !baselineId) && <ObservationPanel observation={reference} title="Reference observation" unavailable={unavailable} />}
      <ObservationPanel observation={result.runObservation} title="Observed response" unavailable={unavailable} />
    </div>
    <section className="panel section-stack"><h2>Revision and testbed evidence</h2>
      <dl className="metadata">
        <div><dt>Fixture revision</dt><dd><code>{result.fixtureRevisionId}</code></dd></div>
        <div><dt>Comparison policy</dt><dd><code>{result.comparisonPolicyRevisionId}</code></dd></div>
        <div><dt>Redaction policy</dt><dd><code>{result.redactionPolicyRevisionId}</code></dd></div>
        <div><dt>Schema source</dt><dd><Status value={result.schemaSource} /></dd></div>
      </dl>
      {result.schema !== undefined && <details><summary>Pinned schema</summary><pre tabIndex={0}>{JSON.stringify(result.schema, null, 2)}</pre></details>}
      {result.baselineTestbed && <TestbedDetails value={result.baselineTestbed} title="Reference testbed" />}
      {result.observedTestbed && <TestbedDetails value={result.observedTestbed} title="Observed testbed" />}
    </section>
    <section className="panel section-stack"><h2>Attempt history</h2>
      {!result.attempts.length && <p className="muted">No agent attempts recorded.</p>}
      <ul className="record-list">{result.attempts.map(attempt => <li key={attempt.taskId + '-' + attempt.attemptNumber}>
        <div><strong>Attempt {attempt.attemptNumber}</strong> <Status value={attempt.state ?? attempt.source} />
          <p>{attempt.source} · {formatTime(attempt.startedAt)}{attempt.durationMs !== undefined && ' · ' + attempt.durationMs + ' ms'}</p>
          <p>{attempt.reasonCode?.replaceAll('_', ' ')} {attempt.requestState?.replaceAll('_', ' ')}</p>
          <small>Correlation <code>{attempt.correlationId}</code> · Lease {attempt.leaseVersion ?? '—'}</small></div>
      </li>)}</ul></section>
    <Reviews api={api} nav={nav} path={'/results/' + id + '/reviews'} target={result} context={result.name} />
    {finding && <EvidenceDrawer finding={finding} result={result} close={() => nav.go({ finding: null }, true)} />}
  </>;
}

function PolicyPreview({ api, result, close }: { api: Api; result: Result; close: () => void }) {
  const [policy, setPolicy] = useState(JSON.stringify(result.comparisonPolicy ?? {}, null, 2));
  const [preview, setPreview] = useState<{ findings: Finding['finding'][]; evidenceComplete: boolean }>();
  const action = useWrite();
  return <Modal title="Preview draft comparison policy" close={close} busy={action.busy}>
    <form className="form" onSubmit={event => {
      event.preventDefault();
      setPreview(undefined);
      void action.run(async () => {
        let draft: unknown;
        try { draft = JSON.parse(policy); }
        catch { throw new Error('Enter a valid comparison policy JSON object.'); }
        const response = await api.request<{ findings: Finding['finding'][]; evidenceComplete: boolean }>(
          '/results/' + result.id + '/policy-preview', { method: 'POST', json: { policy: draft } });
        setPreview(response.data);
      });
    }}>
      <label>Draft policy JSON<textarea rows={10} value={policy} required onChange={event => {
        setPolicy(event.target.value);
        setPreview(undefined);
      }} /></label>
      <Failure error={action.error} />
      <div className="actions"><button disabled={action.busy}>Compare retained responses</button></div>
    </form>
    {preview && <section className="section-stack" aria-label="Preview findings">
      <p role="status">{preview.findings.length ? preview.findings.length + ' preview findings' : 'No preview findings'}
        {' · '}{preview.evidenceComplete ? 'Complete evidence' : 'Incomplete evidence'}</p>
      <ul className="record-list">{preview.findings.map((item, index) => <li key={index}>
        <div><Status value={item.severity} /> <code>{item.pointer || '/'}</code><p>{item.reason}</p></div>
      </li>)}</ul>
    </section>}
  </Modal>;
}
