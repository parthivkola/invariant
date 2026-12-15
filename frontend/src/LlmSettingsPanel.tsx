import { useEffect, useState, type FormEvent } from 'react';
import { Api, type ProjectLlmSettings } from './api';
import { Failure } from './ui';

type Draft = { providerName: string; endpointUrl: string; model: string; apiKey: string; clearApiKey: boolean };

const blank: Draft = { providerName: '', endpointUrl: '', model: '', apiKey: '', clearApiKey: false };

/** Project settings for a client-owned key and any server-approved compatible provider. */
export function LlmSettingsPanel({ api, projectId }: { api: Api; projectId: string }) {
  const [settings, setSettings] = useState<ProjectLlmSettings | null>(null);
  const [etag, setEtag] = useState('');
  const [draft, setDraft] = useState<Draft>(blank);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState('');

  useEffect(() => {
    let active = true;
    setLoading(true);
    setSettings(null);
    setDraft(blank);
    setNotice('');
    setError(null);
    api.request<ProjectLlmSettings>('/projects/' + projectId + '/llm-settings')
      .then(result => {
        if (!active) return;
        setSettings(result.data);
        setEtag(result.etag ?? '');
        setDraft({ providerName: result.data.providerName, endpointUrl: result.data.endpointUrl,
          model: result.data.model, apiKey: '', clearApiKey: false });
      })
      .catch(failure => { if (active) setError(failure); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [api, projectId]);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!settings || busy) return;
    setBusy(true);
    setError(null);
    setNotice('');
    const body: Record<string, string | boolean> = {
      providerName: draft.providerName,
      endpointUrl: draft.endpointUrl,
      model: draft.model,
    };
    if (draft.apiKey) body.apiKey = draft.apiKey;
    if (draft.clearApiKey) body.clearApiKey = true;
    try {
      const result = await api.request<ProjectLlmSettings>('/projects/' + projectId + '/llm-settings',
        { method: 'PUT', etag, json: body });
      setSettings(result.data);
      setEtag(result.etag ?? '');
      setDraft({ providerName: result.data.providerName, endpointUrl: result.data.endpointUrl,
        model: result.data.model, apiKey: '', clearApiKey: false });
      setNotice('Diagnosis provider settings saved.');
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <section className="section-stack" aria-labelledby="llm-settings-heading">
    <div><h2 id="llm-settings-heading">Advisory diagnosis provider</h2>
      <p className="muted">Use your own key with an OpenAI-compatible Chat Completions service. Diagnosis is advisory and does not change replay verdicts.</p>
    </div>
    <Failure error={error} />
    {notice && <p role="status" className="message">{notice}</p>}
    {loading ? <p className="muted">Loading provider settings…</p> : settings && <form className="section-stack" onSubmit={save}>
      <div className="field-grid">
        <label>Provider name<input required maxLength={80} value={draft.providerName}
          onChange={event => setDraft({ ...draft, providerName: event.target.value })} /></label>
        <label>Model<input required maxLength={160} value={draft.model}
          onChange={event => setDraft({ ...draft, model: event.target.value })} /></label>
      </div>
      <label>HTTPS Chat Completions base URL<input type="url" required maxLength={2048}
        placeholder="https://api.example.com/v1" value={draft.endpointUrl}
        onChange={event => setDraft({ ...draft, endpointUrl: event.target.value })} /></label>
      <label>API key<input type="password" autoComplete="new-password" maxLength={4096}
        placeholder={settings.apiKeyConfigured ? 'Saved key remains unchanged' : 'Paste your provider key'}
        value={draft.apiKey} disabled={!settings.encryptionAvailable || draft.clearApiKey}
        onChange={event => setDraft({ ...draft, apiKey: event.target.value })} /></label>
      {settings.apiKeyConfigured && <label className="inline"><input type="checkbox" checked={draft.clearApiKey}
        onChange={event => setDraft({ ...draft, clearApiKey: event.target.checked, apiKey: '' })} />
        Remove the saved key</label>}
      <p className="muted">
        {settings.encryptionAvailable
          ? `The backend encrypts the key at rest. Allowed endpoint hosts: ${settings.allowedHosts.join(', ') || 'none configured'}. Add a host to INVARIANT_LLM_ALLOWED_HOSTS before selecting that provider.`
          : 'Credential storage is not configured. Set INVARIANT_LLM_ENCRYPTION_KEY on the backend before saving a key.'}
      </p>
      <div className="actions"><button className="primary" disabled={busy || !settings.encryptionAvailable}>
        {busy ? 'Saving…' : 'Save provider'}</button>
        {settings.apiKeyConfigured && <span className="muted">A provider key is saved</span>}
      </div>
    </form>}
  </section>;
}
