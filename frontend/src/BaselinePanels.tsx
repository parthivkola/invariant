import { useState, type FormEvent } from 'react';
import { Api, ApiError, type Environment } from './api';
import { activeRun, type Baseline, type Result, type Run } from './execution';
import { CaseList, compareJson, Reviews } from './CasePanels';
import { RunProgress } from './RunPanels';
import { changePage, type Navigation } from './navigation';
import { Failure, focusIssue, formatTime, Link, Loading, Modal, Pager, Retry, Status, useCollection, usePage, useResource, useWrite, TestbedDetails } from './ui';

export function Baselines({ api, project, nav }: { api: Api; project: string; nav: Navigation }) {
  const page = usePage<Baseline>(api, '/projects/' + project + '/baselines', nav, 'baselineCursor', 5000);
  return <>
    <div className="section-heading"><h1>Baselines</h1>
      <Link nav={nav} to={changePage('capture')} className="button primary">Capture baseline</Link></div>
    <Retry error={page.error} retry={page.refresh} first={page.controls.first} />
    {!page.data && !page.error && <Loading label="Loading baselines…" />}
    {page.data && !page.items.length && <p className="panel muted">Capture against a known-good environment to create your first baseline.</p>}
    {!!page.items.length && <ul className="panel record-list">{page.items.map(item => <li key={item.id}>
      <div><strong><Link nav={nav} to={changePage('baseline', { baseline: item.id })}>
        {item.name ?? 'Capture ' + item.id.slice(0, 8)}</Link></strong>
        <p><code>{item.commitSha.slice(0, 12)}</code> · {item.caseCount} cases · {formatTime(item.createdAt)}</p></div>
      <div className="actions"><Status value={item.approvalStatus} />
        <small>{item.mandatoryEvidenceComplete ? 'Mandatory evidence complete' : 'Awaiting usable evidence'}</small></div>
    </li>)}</ul>}
    <Pager {...page.controls} />
  </>;
}

function ApprovalChanges({ api, current, previous }: { api: Api; current: string; previous: string }) {
  const now = useCollection<Result>(api, '/baselines/' + current + '/results');
  const before = useCollection<Result>(api, '/baselines/' + previous + '/results');
  if (now.error || before.error) return <Retry error={now.error || before.error} retry={() => {
    now.refresh(); before.refresh();
  }} />;
  if (now.loading || before.loading) return <Loading label="Comparing with the previous baseline…" />;
  const older = new Map(before.items.map(item => [item.testCaseId, item]));
  const summary: { caseName: string; fields: string[] }[] = [];
  for (const item of now.items) {
    const prior = older.get(item.testCaseId);
    older.delete(item.testCaseId);
    const currentObservation = item.runObservation;
    const previousObservation = prior?.runObservation;
    if (!prior) {
      summary.push({ caseName: item.name, fields: ['Added fixture'] });
    } else if (currentObservation?.bodyState === 'JSON' && previousObservation?.bodyState === 'JSON') {
      const paths = compareJson(previousObservation.body,currentObservation.body,
        [...(previousObservation.redactedPaths ?? []),...(currentObservation.redactedPaths ?? [])])
        .filter(change => !change.masked).map(change => change.pointer || '/');
      if (currentObservation.status !== previousObservation.status) paths.unshift('HTTP status');
      if (paths.length) summary.push({ caseName: item.name, fields: paths });
    } else if (previousObservation?.bodyState !== currentObservation?.bodyState
        || previousObservation?.status !== currentObservation?.status) {
      summary.push({ caseName: item.name, fields: ['Observation changed or unavailable'] });
    }
  }
  for (const item of older.values()) summary.push({ caseName: item.name, fields: ['Removed from suite'] });
  return <details><summary>Changes from the previous baseline</summary>
    {!summary.length ? <p>No changes in the retained response bodies or statuses.</p>
      : <ul>{summary.slice(0,25).map((item,index) => <li key={index}>
        {item.caseName} {item.fields.slice(0,8).map(field => <code className="inline-code" key={field}>{field}</code>)}
        {item.fields.length > 8 && <small> and {item.fields.length - 8} more</small>}
      </li>)}</ul>}
    {summary.length > 25 && <p>Open the case list to inspect the rest of the changes.</p>}
  </details>;
}

export function BaselineDetail({ api, project, nav, id }: { api: Api; project: string; nav: Navigation; id: string }) {
  const baseline = useResource<Baseline>(api, '/baselines/' + id, 3000);
  const item = baseline.data;
  const execution = useResource<Run>(api, item ? '/runs/' + item.captureRunId : null, 2000);
  const environments = useCollection<Environment>(api, '/projects/' + project + '/environments');
  const action = useWrite();
  const [modal, setModal] = useState<'approve' | 'retire'>();
  const [name, setName] = useState('');
  const [rationale, setRationale] = useState('');
  const [confirmed, setConfirmed] = useState(false);
  const [match, setMatch] = useState<string>();
  if (!item) return <><h1>Baseline review</h1>
    <Retry error={baseline.error} retry={baseline.refresh} />{!baseline.error && <Loading label="Loading baseline…" />}</>;
  const environment = environments.items.find(value => value.id === item.environmentId);
  const draft = item.approvalStatus === 'DRAFT';

  function approve(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const json = { name: name.trim(), rationale: rationale.trim(), confirmed };
    void action.run(async () => {
      try {
        await api.request('/baselines/' + id + '/approve', {
          method: 'POST', json, etag: match, key: action.key(json),
        });
        setModal(undefined);
        baseline.refresh();
        action.setNotice('Baseline approved.');
      } catch (problem) {
        focusIssue(form, problem);
        if (problem instanceof ApiError && problem.status === 412) baseline.refresh();
        throw problem;
      }
    });
  }
  return <>
    <div className="breadcrumbs"><Link nav={nav} to={changePage('baselines')}>Baselines</Link></div>
    <div className="section-heading"><h1>{item.name ?? 'Baseline review'}</h1><div className="actions">
      <Status value={item.approvalStatus} />
      {draft && <button className="primary" disabled={!item.mandatoryEvidenceComplete || !baseline.etag}
        onClick={() => { setConfirmed(false); setMatch(baseline.etag); setModal('approve'); }}>Approve baseline</button>}
      {item.approvalStatus === 'APPROVED' && <>
        <Link nav={nav} to={changePage('replay', { useBaseline: id })} className="button primary">New replay</Link>
        <button onClick={() => { setMatch(baseline.etag); setModal('retire'); }}>Retire baseline</button>
      </>}
    </div></div>
    <Retry error={baseline.error} retry={baseline.refresh} />
    {action.notice && <p className="message" role="status">{action.notice}</p>}
    <section className="panel section-stack">
      <dl className="metadata">
        <div><dt>Source environment</dt><dd>{environment?.alias ?? item.environmentId} · Revision {item.environmentVersion}</dd></div>
        <div><dt>Commit</dt><dd><code>{item.commitSha}</code></dd></div>
        <div><dt>Required evidence</dt><dd>{item.mandatoryEvidenceComplete ? 'Complete' : 'Incomplete'}</dd></div>
        <div><dt>Previous baseline</dt><dd>{item.previousBaselineId ? <Link nav={nav}
          to={changePage('baseline', { baseline: item.previousBaselineId })}><code>{item.previousBaselineId}</code></Link>
          : 'First capture'}</dd></div>
        {item.approvedBy && <div><dt>Approved by</dt><dd>{item.approvedBy} · {formatTime(item.approvedAt)}</dd></div>}
        {item.rationale && <div><dt>Rationale</dt><dd>{item.rationale}</dd></div>}
      </dl>
      <TestbedDetails value={item.testbed} />
      <Link nav={nav} to={changePage('run', { run: item.captureRunId })}>Open capture execution</Link>
    </section>
    <Retry error={execution.error} retry={execution.refresh} />
    {execution.data && <section className="panel section-stack"><div className="section-heading"><h2>Capture progress</h2>
      <Status value={execution.data.status} /></div>
      <RunProgress run={execution.data} />
      {!!execution.data.agents.length && <p>Capture agents {execution.data.agents.map(agent => agent.id.slice(0, 8) + ' (' + agent.state + ')').join(', ')}</p>}
    </section>}
    {draft && !item.mandatoryEvidenceComplete && <p className="message">Approval requires usable evidence for every mandatory case.</p>}
    <CaseList api={api} nav={nav} run={item.captureRunId} live={activeRun(execution.data)} baseline={id} archived={!draft} />
    <Reviews api={api} nav={nav} path={'/baselines/' + id + '/reviews'} context={item.name ?? 'this captured baseline'} />
    {modal === 'approve' && <Modal title="Confirm baseline approval" close={() => setModal(undefined)} busy={action.busy}>
      <form className="form" onSubmit={approve}>
        <p>Approve {item.caseCount} pinned cases from {environment?.alias ?? 'the source environment'} at <code>{item.commitSha.slice(0, 12)}</code>.</p>
        <Failure error={action.error} />
        {item.previousBaselineId ? <ApprovalChanges api={api} current={id} previous={item.previousBaselineId} />
          : <p className="muted">This is the first baseline for this project.</p>}
        <label>Baseline name<input required data-field="/name" value={name} onChange={event => setName(event.target.value)} /></label>
        <label>Approval rationale<textarea required data-field="/rationale" rows={3} value={rationale}
          onChange={event => setRationale(event.target.value)} /></label>
        <label className="inline"><input type="checkbox" checked={confirmed} onChange={event => setConfirmed(event.target.checked)} />
          I reviewed the capture and approve this immutable revision.</label>
        {action.error instanceof ApiError && action.error.status === 412 &&
          <button type="button" onClick={() => { setModal(undefined); baseline.refresh(); }}>Return to updated capture</button>}
        <button className="primary" disabled={action.busy || !confirmed || !item.mandatoryEvidenceComplete || !name.trim() || !rationale.trim()}>
          Approve revision</button>
      </form>
    </Modal>}
    {modal === 'retire' && <Modal title="Retire approved baseline" busy={action.busy} close={() => setModal(undefined)}>
      <p>Retire {item.name}? Existing runs keep this snapshot.</p>
      <Failure error={action.error} />
      <button disabled={action.busy} onClick={() => void action.run(async () => {
        await api.request('/baselines/' + id + '/retire', { method: 'POST', etag: match });
        setModal(undefined);
        baseline.refresh();
        action.setNotice('Baseline retired.');
      })}>Confirm retirement</button>
    </Modal>}
  </>;
}
