import { useState } from 'react';
import { Api } from './api';
import { Failure, formatTime, Retry, useCollection, useWrite } from './ui';

type Token = { id: string; name: string; scopes: string[]; expiresAt: string; revokedAt: string | null };
const gateScopes = ['runs:submit', 'runs:read', 'agents:bootstrap'];

export function CiCredentials({ api, project }: { api: Api; project: string }) {
  const path = '/projects/' + project + '/ci-tokens';
  const tokens = useCollection<Token>(api, path);
  const action = useWrite();
  const [name, setName] = useState('');
  const [replacement, setReplacement] = useState('');
  const [scopes, setScopes] = useState(gateScopes);
  const [credential, setCredential] = useState('');

  return <section className="panel section-stack">
    <h2>CI release gate</h2>
    <Retry error={tokens.error} retry={tokens.refresh} />
    <Failure error={action.error} />
    <form className="form" onSubmit={event => {
      event.preventDefault();
      void action.run(async () => {
        setCredential('');
        const { data } = await api.request<{ credential: string }>(path, { method: 'POST', json: {
          name, scopes, expiresAt: new Date(Date.now() + 7 * 24 * 60 * 60 * 1000).toISOString(),
          ...(replacement && { replacesTokenId: replacement }),
        } });
        setCredential(data.credential);
        setName('');
        setReplacement('');
        tokens.refresh();
      });
    }}>
      <label>Token name<input required maxLength={200} value={name} onChange={event => setName(event.target.value)} /></label>
      <fieldset><legend>Token permissions</legend>{gateScopes.map(scope =>
        <label className="inline" key={scope}><input type="checkbox" checked={scopes.includes(scope)}
          onChange={event => setScopes(event.target.checked ? [...scopes, scope] : scopes.filter(item => item !== scope))} />
          {scope}</label>)}</fieldset>
      <label>Replace token<select value={replacement} onChange={event => setReplacement(event.target.value)}>
        <option value="">New CI identity</option>
        {tokens.items.filter(token => !token.revokedAt).map(token => <option key={token.id} value={token.id}>{token.name}</option>)}
      </select></label>
      <button disabled={action.busy || !scopes.length}>Issue token for 7 days</button>
    </form>
    {credential && <div>
      <p>Save this one-time value as the <code>INVARIANT_CI_TOKEN</code> GitHub secret. Revoke the old token after switching CI.</p>
      <label>CI token<input readOnly value={credential} /></label>
      <button onClick={() => setCredential('')}>Hide token</button>
    </div>}
    {tokens.items.length > 0 && <ul>{tokens.items.map(token => <li key={token.id}>
      {token.name} · {token.revokedAt ? 'Revoked' : 'Expires ' + formatTime(token.expiresAt)} · {token.scopes.join(', ')}
      {!token.revokedAt && <button disabled={action.busy} onClick={() => void action.run(async () => {
        await api.request('/ci-tokens/' + token.id + '/revoke', { method: 'POST' });
        tokens.refresh();
      })}>Revoke token</button>}
    </li>)}</ul>}
  </section>;
}
