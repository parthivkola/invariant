import { useState, type FormEvent } from 'react';
import { Api, type Environment } from './api';
import type { Agent } from './execution';
import type { Navigation } from './navigation';
import { changePage } from './navigation';
import { Failure, formatTime, Link, Loading, Modal, Pager, Retry, Status, useCollection, usePage, useResource, useWrite } from './ui';

type Enrollment = { enrollmentId: string; enrollmentCredential: string; expiresAt: string };

const agentDownload = import.meta.env.VITE_INVARIANT_AGENT_RELEASES
  || 'https://github.com/parthivkola/invariant/releases/latest/download/invariant-agent.jar';
const agentVerification = 'https://github.com/parthivkola/invariant/blob/main/docs/hosted-customer-runbook.md#customer-and-agent-onboarding';

export function AgentPanel({ api, project, nav, canManage }: { api: Api; project: string; nav: Navigation; canManage: boolean }) {
  const agentPage = usePage<Agent>(api, '/projects/' + project + '/agents', nav, 'agentCursor', 5000);
  const environments = useCollection<Environment>(api, '/projects/' + project + '/environments');
  const action = useWrite();
  const [mode, setMode] = useState<'enroll' | 'bindings' | 'revoke' | null>(null);
  const [chosen, setChosen] = useState<Agent>();
  const [name, setName] = useState('');
  const [bindings, setBindings] = useState<string[]>([]);
  const [issued, setIssued] = useState<Enrollment>();
  const [bindingsLoaded, setBindingsLoaded] = useState(false);
  const routing = useResource<{ environmentIds: string[] }>(api, mode === 'bindings' && chosen ? '/agents/' + chosen.id + '/environments' : null);
  const readyBindings = bindingsLoaded ? bindings : routing.data?.environmentIds ?? [];
  const options = environments.items.filter(item => !item.retiredAt);
  function close() {
    setMode(null);
    setIssued(undefined);
    setChosen(undefined);
    setBindingsLoaded(false);
    setBindings([]);
  }
  function submit(event: FormEvent) {
    event.preventDefault();
    void action.run(async () => {
      if (mode === 'enroll') {
        const response = await api.request<Enrollment>('/projects/' + project + '/agent-enrollments',
          { method: 'POST', json: { name: name.trim(), environmentIds: bindings } });
        setIssued(response.data);
        action.setNotice('Enrollment credential issued.');
        return;
      }
      if (!chosen) return;
      if (mode === 'bindings') {
        await api.request('/agents/' + chosen.id + '/environments', {
          method: 'PUT', etag: routing.etag, json: { environmentIds: readyBindings },
        });
      } else if (mode === 'revoke') {
        await api.request('/agents/' + chosen.id + '/revoke', { method: 'POST' });
      }
      action.setNotice(mode === 'revoke' ? 'Agent revoked.' : 'Agent bindings updated.');
      close();
      agentPage.refresh();
    });
  }
  function toggle(id: string, enabled: boolean) {
    const selected = mode === 'bindings' ? readyBindings : bindings;
    setBindingsLoaded(true);
    setBindings(enabled ? [...selected, id] : selected.filter(value => value !== id));
  }

  return <>
    <div className="section-heading"><h1>Client agents</h1>
      {canManage && <button className="primary" disabled={!options.length} onClick={() => {
        setName(''); setBindings([]); setIssued(undefined); setMode('enroll');
      }}>Enroll agent</button>}</div>
    <p className="muted">Agents connect over outbound HTTPS. Configure target URLs and credentials on the agent host.</p>
    <div className="actions">
      <a className="button" href={agentDownload}>Download agent</a>
      <a href={agentVerification} target="_blank" rel="noreferrer">Verify the agent</a>
    </div>
    <Retry error={agentPage.error} retry={agentPage.refresh} first={agentPage.controls.first} />
    <Retry error={environments.error} retry={environments.refresh} />
    {action.notice && !mode && <p role="status" className="message">{action.notice}</p>}
    {!agentPage.data && !agentPage.error && <Loading label="Loading agents…" />}
    {!options.length && !environments.loading && <p className="panel">Create an environment before enrolling an agent.{' '}
      <Link nav={nav} to={changePage('environments')}>Configure environments</Link></p>}
    {agentPage.data && !agentPage.items.length && <p className="panel muted">No enrolled agents. Issued credentials appear here once the agent completes enrollment.</p>}
    {!!agentPage.items.length && <ul className="panel record-list">{agentPage.items.map(agent => <li key={agent.id}><div>
      <strong>{agent.name}</strong> <Status value={agent.state} />
      <p>Last seen {formatTime(agent.lastSeenAt)}{agent.agentVersion && ' · ' + agent.agentVersion}</p>
      <ul className="agent-scopes">{agent.environmentIds.map(id => {
        const check = agent.readiness.find(item => item.environmentId === id);
        return <li key={id}>{environments.items.find(item => item.id === id)?.alias ?? id}
          {check && <small>{check.state}{check.reasonCode && ' · ' + check.reasonCode.replaceAll('_', ' ')}</small>}</li>;
      })}</ul></div>
      {canManage && agent.state !== 'REVOKED' && <div className="actions">
        {!agent.runId && <button onClick={() => { setChosen(agent); setMode('bindings'); }}>Edit bindings</button>}
        <button onClick={() => { setChosen(agent); setMode('revoke'); }}>Revoke agent</button>
      </div>}</li>)}</ul>}
    <Pager {...agentPage.controls} />
    {mode && <Modal title={mode === 'enroll' ? 'Enroll agent' : mode === 'bindings' ? 'Edit environment bindings' : 'Revoke agent'}
      close={close} busy={action.busy}>
      <Failure error={action.error} />
      {issued ? <section className="section-stack">
        <p>Copy this one-time credential before closing. It expires at {formatTime(issued.expiresAt)}.</p>
        <label>Enrollment credential<input readOnly value={issued.enrollmentCredential} className="code" /></label>
        <button type="button" onClick={() => void action.run(async () => {
          await navigator.clipboard.writeText(issued.enrollmentCredential);
          action.setNotice('Enrollment credential copied.');
        })}>Copy enrollment credential</button>
        {action.notice && <p className="message" role="status">{action.notice}</p>}
        <pre tabIndex={0}>java -jar invariant-agent.jar enroll https://your-control-plane</pre>
        <p className="muted">Supply the credential in <code>INVARIANT_ENROLLMENT_CREDENTIAL</code> on the agent host.</p>
      </section> : <form onSubmit={submit} className="form">
        {mode === 'enroll' && <label>Agent name<input required value={name} onChange={event => setName(event.target.value)} /></label>}
        {mode === 'bindings' && <Retry error={routing.error} retry={routing.refresh} />}
        {mode !== 'revoke' && <fieldset><legend>Environment bindings</legend>{options.map(item =>
          <label className="inline" key={item.id}><input type="checkbox"
            checked={(mode === 'bindings' ? readyBindings : bindings).includes(item.id)}
            onChange={event => toggle(item.id, event.target.checked)} />{item.alias} · {item.role.replaceAll('_', ' ')}</label>)}</fieldset>}
        {mode === 'revoke' && <p>Revoking {chosen?.name} stops its access to tasks and fences its active leases.</p>}
        <button className="primary" disabled={action.busy || (mode === 'bindings' && !routing.etag)
          || (mode === 'enroll' && (!bindings.length || !name.trim()))}>
          {mode === 'enroll' ? 'Issue enrollment credential' : mode === 'bindings' ? 'Save bindings' : 'Confirm revocation'}</button>
      </form>}
    </Modal>}
  </>;
}
