import { useCallback, useEffect, useState } from 'react';
import { Api } from './api';
import { Failure } from './ui';

type Invitation = { id: string; token: string };
type Member = { id: string; role: string };

export function WorkspaceMembers({ api, workspace }: { api: Api; workspace: string }) {
  const [email, setEmail] = useState('');
  const [invitation, setInvitation] = useState<Invitation>();
  const [members, setMembers] = useState<Member[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const root = '/workspaces/' + workspace;
  const refresh = useCallback(async () => {
    try { setMembers((await api.request<Member[]>(root + '/members')).data); }
    catch (failure) { setError(failure); }
  }, [api, root]);
  useEffect(() => { void refresh(); }, [refresh]);
  async function act(action: () => Promise<void>) {
    setBusy(true);
    setError(null);
    try { await action(); }
    catch (failure) { setError(failure); }
    finally { setBusy(false); }
  }
  return <section className="panel section-stack">
    <h2>Workspace members</h2>
    <Failure error={error} />
    <form className="form" onSubmit={event => {
      event.preventDefault();
      void act(async () => {
        setInvitation((await api.request<Invitation>(root + '/invitations', { method: 'POST', json: { email } })).data);
        setEmail('');
      });
    }}>
      <label>Invite by verified email<input type="email" required maxLength={254} value={email}
        onChange={event => setEmail(event.target.value)} /></label>
      <button disabled={busy}>Create invitation</button>
    </form>
    {invitation && <div className="section-stack">
      <p>Share this one-use invitation privately. It expires in 24 hours.</p>
      <label>Invitation link<input readOnly value={location.origin + '/#invite=' + encodeURIComponent(invitation.token)} /></label>
      <label>Invitation code<input readOnly value={invitation.token} /></label>
      <button disabled={busy} onClick={() => void act(async () => {
        await api.request(root + '/invitations/' + invitation.id, { method: 'DELETE' });
        setInvitation(undefined);
      })}>Revoke invitation</button>
    </div>}
    <ul>{members.map(member => <li key={member.id}>
      {member.role === 'OWNER' ? 'Owner' : member.id}
      {member.role === 'MEMBER' && <button disabled={busy} onClick={() => void act(async () => {
        await api.request(root + '/members/' + member.id, { method: 'DELETE' });
        await refresh();
      })}>Revoke access</button>}
    </li>)}</ul>
  </section>;
}
