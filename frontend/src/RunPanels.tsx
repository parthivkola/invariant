import { useEffect, useState, type FormEvent } from 'react';
import { Api, type Environment } from './api';
import { activeRun, type Baseline, type Overview, type Latency, type Result, type Run, type Testbed } from './execution';
import { changePage, filters, type Navigation } from './navigation';
import { CaseList } from './CasePanels';
import { Failure, formatTime, Link, Loading, Pager, Retry, Status, useCollection, usePage, useResource, useWrite, focusIssue, TestbedDetails } from './ui';

type Context = { api: Api; project: string; nav: Navigation };
const choices = {
  mode: ['CAPTURE', 'REPLAY'],
  status: ['QUEUED', 'RUNNING', 'COMPLETED', 'ERROR'],
  verdict: ['PASS', 'FAIL', 'ERROR', 'INCONCLUSIVE'],
};
const labels = { mode: 'Mode', status: 'Execution status', verdict: 'Verdict' };

export function OverviewPanel({ api, project, nav }: Context) {
  const overview = useResource<Overview>(api, '/projects/' + project + '/overview', 5000);
  const latest = overview.data?.latestReplay;
  return <>
    <div className="section-heading"><h1>Overview</h1>
      <Link nav={nav} to={changePage('replay')} className="button primary">New replay</Link></div>
    <Retry error={overview.error} retry={overview.refresh} />
    {!overview.data && !overview.error && <Loading label="Loading overview…" />}
    {overview.data && <>
      <dl className="metrics">{Object.entries({
        Pass: overview.data.verdictCounts.passCount, Fail: overview.data.verdictCounts.failCount,
        Error: overview.data.verdictCounts.errorCount, Inconclusive: overview.data.verdictCounts.inconclusiveCount,
      }).map(([name, value]) => <div key={name}><dt>{name}</dt><dd>{value}</dd></div>)}</dl>
      {latest ? <section className="panel">
        <div className="section-heading"><h2>Latest replay</h2><Status value={latest.verdict ?? latest.status} /></div>
        <RunProgress run={latest} />
        <p>{overview.data.blockingFindingCount} blocking findings</p>
        <Link nav={nav} to={changePage('run', { run: latest.id })}>Open replay</Link>
      </section> : <p className="panel muted">No replays yet. Approve a baseline to start one.</p>}
      <TrendPanel api={api} project={project} nav={nav} />
      <RunHistory api={api} project={project} nav={nav} compact />
    </>}
  </>;
}

type TrendPoint = {
  resultId: string; name: string; testCaseId: string; runId: string; completedAt: string;
  baselineId: string; environmentId: string; latency: Latency;
};

function TrendPanel({ api, project, nav }: Context) {
  const [fixture, setFixture] = useState('');
  const [group, setGroup] = useState('');
  const recent = useResource<{ points: TrendPoint[] }>(api, '/projects/' + project + '/trends');
  const filtered = useResource<{ points: TrendPoint[] }>(api,
    fixture ? '/projects/' + project + '/trends?fixtureId=' + encodeURIComponent(fixture) : null);
  const points = fixture ? filtered.data?.points : recent.data?.points;
  const matching = group || (points?.[0] ? points[0].baselineId + points[0].environmentId + points[0].testCaseId : '');
  const groups = new Map(points?.map(point => [
    point.baselineId + point.environmentId + point.testCaseId,
    point.name + ' · baseline ' + point.baselineId.slice(0, 8) + ' · environment ' + point.environmentId.slice(0, 8),
  ]));
  const series = points?.filter(point => point.baselineId + point.environmentId + point.testCaseId === matching)
    .slice(0, 12).reverse() ?? [];
  const peak = Math.max(1, ...series.map(point => point.latency.candidateMedianMs ?? 0));
  return <section className="panel section-stack"><h2>Latency trends</h2>
    <Retry error={recent.error ?? filtered.error} retry={fixture ? filtered.refresh : recent.refresh} />
    {recent.data && !recent.data.points.length && <p className="muted">No comparable repeated measurements yet.</p>}
    {!!recent.data?.points.length && <div className="field-grid">
      <label>Fixture<select value={fixture} onChange={event => { setFixture(event.target.value); setGroup(''); }}>
        <option value="">Recent fixtures</option>
        {[...new Map(recent.data.points.map(point => [point.testCaseId, point.name]))].map(([id, name]) =>
          <option key={id} value={id}>{name}</option>)}
      </select></label>
      {!!groups.size && <label>Measurement series<select value={matching} onChange={event => setGroup(event.target.value)}>
        {[...groups].map(([id, label]) => <option key={id} value={id}>{label}</option>)}
      </select></label>}
    </div>}
    {!!series.length && <ol className="record-list">
      {series.map(point => <li key={point.resultId}>
        <div><Link nav={nav} to={changePage('case', { run: point.runId, result: point.resultId })}>{formatTime(point.completedAt)}</Link>
          <p>{point.latency.candidateMedianMs} ms median · reference {point.latency.baselineMedianMs} ms</p>
          <meter aria-label="Candidate median latency" min={0} max={peak} value={point.latency.candidateMedianMs ?? 0} />
        </div>
      </li>)}
    </ol>}
  </section>;
}

export function RunHistory({ api, project, nav, compact = false }: Context & { compact?: boolean }) {
  const query = filters(nav.params, Object.keys(choices).concat('commitSha'));
  if (compact) {
    for (const key of [...query.keys()]) query.delete(key);
  }
  query.set('projectId', project);
  const page = usePage<Run>(api, '/runs?' + query, nav, compact ? 'overviewCursor' : 'runCursor');
  const currentCommit = nav.params.get('commitSha') ?? '';
  const [commit, setCommit] = useState(currentCommit);
  useEffect(() => setCommit(currentCommit), [currentCommit]);
  const filtered = [...query.keys()].some(key => key !== 'projectId');
  return <>
    <div className="section-heading">
      {compact ? <h2>Recent runs</h2> : <h1>Runs</h1>}
      {!compact && <Link nav={nav} to={changePage('replay')} className="button primary">New replay</Link>}
    </div>
    {!compact && <form className="panel form" onSubmit={event => {
      event.preventDefault();
      nav.go({ commitSha: commit.trim(), runCursor: null, runCursorBack: null });
    }}>
      <div className="field-grid">
        {(Object.entries(choices) as [keyof typeof choices, string[]][]).map(([name, options]) =>
          <label key={name}>{labels[name]}<select value={nav.params.get(name) ?? ''} onChange={event =>
            nav.go({ [name]: event.target.value, runCursor: null, runCursorBack: null })}>
            <option value="">All</option>
            {options.map(value => <option key={value} value={value}>{value}</option>)}
          </select></label>)}
        <label>Commit SHA<input value={commit} onChange={event => setCommit(event.target.value)}
          pattern="[a-fA-F0-9]{40}([a-fA-F0-9]{24})?" /></label>
      </div>
      <div className="actions"><button>Filter by commit</button>
        {filtered && <button type="button" onClick={() => {
          setCommit('');
          nav.go({ mode: null, status: null, verdict: null, commitSha: null, runCursor: null, runCursorBack: null });
        }}>Clear filters</button>}</div>
    </form>}
    <Retry error={page.error} retry={page.refresh} first={page.controls.first} />
    {!page.data && !page.error && <Loading label="Loading runs…" />}
    {page.data && !page.items.length && <p className="panel muted">{filtered ? 'No runs match these filters.' : 'No runs yet.'}</p>}
    {!!page.items.length && <ul className="panel record-list">
      {page.items.map(run => <li key={run.id}>
        <div><strong><Link nav={nav} to={changePage('run', { run: run.id, from: compact ? 'overview' : 'runs' })}>
          {run.mode === 'CAPTURE' ? 'Capture' : 'Replay'} <code>{run.id.slice(0, 8)}</code>
        </Link></strong><p><code>{run.commitSha.slice(0, 12)}</code> · <time>{formatTime(run.createdAt)}</time></p></div>
        <div className="actions"><small>{run.progress.cases.completed}/{run.progress.cases.total} cases</small>
          <Status value={run.verdict ?? run.status} /></div>
      </li>)}
    </ul>}
    <Pager {...page.controls} />
  </>;
}

export function RunProgress({ run }: { run: Run }) {
  const cases = run.progress.cases;
  return <div className="progress-block">
    <div className="actions"><strong>{cases.completed} of {cases.total} cases completed</strong>
      <small>{cases.successful} successful · {cases.errored} errored</small></div>
    <progress aria-label="Completed cases" value={cases.completed} max={cases.total || 1} />
    <dl className="metadata task-counts">{Object.entries({
      Pending: run.progress.tasks.pending, Running: run.progress.tasks.running, Succeeded: run.progress.tasks.succeeded,
      'Retry wait': run.progress.tasks.retryWait, 'Terminal error': run.progress.tasks.terminalError,
    }).map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
  </div>;
}

export function RunDetail({ api, project, nav, id }: Context & { id: string }) {
  // Start with polling, then stop network refresh once the API reports a terminal run.
  const [finished, setFinished] = useState(false);
  const run = useResource<Run>(api, '/runs/' + id, finished ? 0 : 2000);
  const environments = useCollection<Environment>(api, '/projects/' + project + '/environments');
  const data = run.data;
  const action = useWrite();
  useEffect(() => { if (data && !activeRun(data)) setFinished(true); }, [data]);
  if (!data) return <><h1>Run details</h1><Retry error={run.error} retry={run.refresh} />
    {!run.error && <Loading label="Loading run…" />}</>;
  const environment = environments.items.find(item => item.id === data.environmentId);
  const active = activeRun(data);
  return <>
    <div className="breadcrumbs"><Link nav={nav} to={changePage(nav.params.get('from') === 'overview' ? 'overview' : 'runs')}>Runs</Link>
      <span aria-hidden="true">/</span><code>{id.slice(0, 8)}</code></div>
    <div className="section-heading"><h1>{data.mode === 'CAPTURE' ? 'Capture details' : active ? 'Live replay' : 'Replay results'}</h1>
      <div className="actions">
        {data.mode === 'REPLAY' && !active && <Link nav={nav} to={changePage('replay', { replayFrom: id })} className="button">Replay again</Link>}
        {data.mode === 'CAPTURE' && <Link nav={nav} to={changePage('baseline', { baseline: data.baselineId })} className="button">Review baseline</Link>}
        {!active && ['json', 'junit'].map(format => <button key={format} disabled={action.busy} onClick={() =>
          void action.run(async () => {
            await api.download('/runs/' + id + '/report?format=' + format, 'invariant-' + id + (format === 'json' ? '.json' : '.xml'));
            action.setNotice('Redacted report downloaded.');
          })}>{format === 'json' ? 'Export JSON' : 'Export JUnit'}</button>)}
      </div></div>
    <Retry error={run.error} retry={run.refresh} />
    <Failure error={action.error} />
    <p role="status" className="sr-only">{active ? 'Execution ' + data.status : data.verdict ? 'Run verdict ' + data.verdict : 'Capture ' + data.status}</p>
    {action.notice && <p role="status" className="message">{action.notice}</p>}
    <section className="panel section-stack">
      <div className="section-heading"><div className="actions"><Status value={data.status} />
        {data.verdict ? <Status value={data.verdict} /> : active && <span className="muted">Verdict pending</span>}</div>
        <Link nav={nav} to={changePage('baseline', { baseline: data.baselineId })}>Pinned baseline</Link></div>
      <RunProgress run={data} />
      <dl className="metadata">
        <div><dt>Environment</dt><dd>{environment?.alias ?? data.environmentId} · Revision {data.environmentVersion}</dd></div>
        <div><dt>Commit</dt><dd><code>{data.commitSha}</code></dd></div>
        <div><dt>Deadline</dt><dd>{formatTime(data.deadlineAt)}</dd></div>
        {data.reasonCode && <div><dt>Execution reason</dt><dd>{data.reasonCode.replaceAll('_', ' ')}</dd></div>}
      </dl>
      <TestbedDetails value={data.testbed} />
    </section>
    <section className="panel section-stack">
      <div className="section-heading"><h2>Agents</h2><Link nav={nav} to={changePage('agents')}>Agent settings</Link></div>
      {!data.agents.length ? <p className="muted">{active ? 'Waiting for an eligible agent to claim work.' : 'No agent claimed work.'}</p>
        : <ul className="record-list">{data.agents.map(agent => <li key={agent.id}>
          <div><code>{agent.id}</code><p>Last seen {formatTime(agent.lastSeenAt)} · {agent.activeLeases} active leases</p></div>
          <Status value={agent.state} /></li>)}</ul>}
    </section>
    <CaseList api={api} nav={nav} run={id} live={active} />
  </>;
}

const testbedFields = [
  ['seedVersion', 'Seed version'], ['dependencyVersion', 'Dependency version'], ['settingsVersion', 'Settings version'],
] as const;

export function SchedulePanel({ api, project, nav, mode, original }: Context & { mode: 'capture' | 'replay'; original?: Run }) {
  const environments = useCollection<Environment>(api, '/projects/' + project + '/environments');
  const baselines = useCollection<Baseline>(api, '/projects/' + project + '/baselines');
  const replay = mode === 'replay';
  const [environment, setEnvironment] = useState(original?.environmentId ?? '');
  const [baseline, setBaseline] = useState(original?.baselineId ?? nav.params.get('useBaseline') ?? '');
  const [commit, setCommit] = useState(original?.commitSha ?? '');
  const [measureLatency, setMeasureLatency] = useState(original?.measureLatency ?? false);
  const [testbed, setTestbed] = useState<Testbed>(original?.testbed ?? { concurrency: 1 });
  const available = environments.items.filter(item => !item.retiredAt && item.role === (replay ? 'CANDIDATE' : 'KNOWN_GOOD'));
  const approved = baselines.items.filter(item => item.approvalStatus === 'APPROVED');
  const selected = approved.find(item => item.id === baseline);
  const action = useWrite();
  const agentRouting = useCollection<import('./execution').Agent>(api, '/projects/' + project + '/agents');
  const matching = agentRouting.items.filter(agent => !agent.runId && agent.environmentIds.includes(environment));
  const ready = matching.some(agent => agent.state === 'ONLINE'
    && agent.readiness.some(item => item.environmentId === environment && item.state === 'READY'));

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const payload = {
      ...(replay ? { baselineRevisionId: baseline, candidateEnvironmentId: environment } : { environmentId: environment }),
      commitSha: commit.trim(), testbed, ...(measureLatency ? { measureLatency } : {}),
    };
    void action.run(async () => {
      try {
        const accepted = await api.request<{ runId: string }>(replay ? '/runs' : '/projects/' + project + '/baselines',
          { method: 'POST', json: payload, key: action.key(payload) });
        nav.go(changePage('run', { run: accepted.data.runId, from: 'runs' }));
      } catch (problem) {
        focusIssue(form, problem);
        throw problem;
      }
    });
  }

  return <>
    <h1>{replay ? 'New replay' : 'Capture baseline'}</h1>
    <Retry error={environments.error} retry={environments.refresh} />
    {replay && <Retry error={baselines.error} retry={baselines.refresh} />}
    {!environments.loading && !available.length && <p className="panel">Add an active {replay ? 'candidate' : 'known-good'} environment to continue.{' '}
      <Link nav={nav} to={changePage('environments')}>Configure environments</Link></p>}
    {replay && !baselines.loading && !approved.length && <p className="panel">Approve a baseline to start a replay.{' '}
      <Link nav={nav} to={changePage('baselines')}>Open baselines</Link></p>}
    <form className="panel form" onSubmit={submit}>
      <Failure error={action.error} />
      <div className="field-grid">
        <label>{replay ? 'Candidate environment' : 'Known-good environment'}
          <select required aria-label={replay ? 'Candidate environment' : 'Known-good environment'} data-field={replay ? '/candidateEnvironmentId' : '/environmentId'}
            value={environment} onChange={event => setEnvironment(event.target.value)}>
            <option value="">Choose environment</option>
            {available.map(item => <option value={item.id} key={item.id}>{item.alias} · Revision {item.version}</option>)}
          </select></label>
        {replay && <label>Approved baseline<select required aria-label="Approved baseline" data-field="/baselineRevisionId" value={baseline}
          onChange={event => setBaseline(event.target.value)}>
          <option value="">Choose baseline</option>
          {approved.map(item => <option key={item.id} value={item.id}>{item.name} · {item.caseCount} cases</option>)}
        </select></label>}
        <label>{replay ? 'Candidate commit SHA' : 'Known-good commit SHA'}<input required
          data-field="/commitSha" spellCheck={false} className="code" pattern="[a-fA-F0-9]{40}([a-fA-F0-9]{24})?"
          title="Enter a full 40- or 64-character Git commit SHA" value={commit} onChange={event => setCommit(event.target.value)} /></label>
      </div>
      {selected && <p className="muted">{selected.caseCount} pinned cases · Reference <code>{selected.commitSha.slice(0, 12)}</code></p>}
      {environment && <p className="muted">{ready ? 'A bound agent is ready.' : 'This run can queue while an agent starts.'}{' '}
        <Link nav={nav} to={changePage('agents')}>Agent routing</Link></p>}
      <label className="inline"><input type="checkbox" checked={measureLatency}
        onChange={event => setMeasureLatency(event.target.checked)} />
        Measure latency on read-only fixtures with 10 samples after warm-up</label>
      <fieldset><legend>Testbed evidence</legend>
        <div className="field-grid">{testbedFields.map(([field, label]) =>
          <label key={field}>{label}<input required data-field={'/testbed/' + field}
            pattern="[A-Za-z0-9][A-Za-z0-9._\-]{0,127}" value={testbed[field] ?? ''}
            onChange={event => setTestbed({ ...testbed, [field]: event.target.value })} /></label>)}
          <label>Concurrency<input type="number" required min="1" max="10" data-field="/testbed/concurrency"
            value={testbed.concurrency ?? 1} onChange={event => setTestbed({ ...testbed, concurrency: Number(event.target.value) })} /></label>
        </div>
        <div className="actions">
          <label className="inline"><input type="checkbox" checked={testbed.isolationConfirmed ?? false}
            onChange={event => setTestbed({ ...testbed, isolationConfirmed: event.target.checked })} />Isolation confirmed</label>
          <label className="inline"><input type="checkbox" checked={testbed.resetConfirmed ?? false}
            onChange={event => setTestbed({ ...testbed, resetConfirmed: event.target.checked })} />Reset confirmed</label>
        </div>
      </fieldset>
      <div className="actions">
        <button className="primary" disabled={action.busy || !available.some(item => item.id === environment) || replay && !selected}>
          {replay ? 'Start replay' : 'Start capture'}</button>
        <Link nav={nav} to={changePage(replay ? 'runs' : 'baselines')} className="button">Cancel</Link>
      </div>
    </form>
  </>;
}

export function ReplayAgain({ api, project, nav, run }: Context & { run: string }) {
  const original = useResource<Run>(api, '/runs/' + run);
  return original.data ? <SchedulePanel api={api} project={project} nav={nav} mode="replay" original={original.data} />
    : <><h1>New replay</h1><Retry error={original.error} retry={original.refresh} />
      {!original.error && <Loading label="Loading replay settings…" />}</>;
}
