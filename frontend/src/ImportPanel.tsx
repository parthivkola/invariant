import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Api, type FixtureInput, type Issue } from './api';
import { Failure, Issues } from './ui';
import example from '../../docs/formats/fixtures.import-example.json?raw';

type Preview = {
  previewId: string;
  expiresAt: string;
  parsed: number;
  ready: number;
  duplicate: number;
  invalid: number;
  rows: { rowIndex: number; disposition: 'READY' | 'DUPLICATE' | 'INVALID';
          normalized?: FixtureInput; issues: Issue[] }[];
};

type ImportResult = { imported: number; skippedDuplicate: number; skippedInvalid: number };

const label = { READY: 'Ready', DUPLICATE: 'Duplicate', INVALID: 'Invalid' };

export function ImportPanel({ api, project, onImported }: {
  api: Api; project: string; onImported: (summary: string) => void;
}) {
  const collection = '/projects/' + project + '/test-cases/imports';
  const [source, setSource] = useState('');
  const [review, setReview] = useState<{ preview: Preview; key: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const active = useRef(false);
  const preview = review?.preview;

  useEffect(() => {
    active.current = true;
    return () => { active.current = false; };
  }, []);

  function changeSource(value: string) {
    setSource(value);
    setReview(null);
    setError(null);
  }

  async function inspect(event: FormEvent) {
    event.preventDefault();
    if (busy || !source.trim()) return;
    setBusy(true);
    setError(null);
    try {
      // Send the original text so the server can detect duplicate JSON keys.
      const { data } = await api.request<Preview>(collection + '/preview', { method: 'POST', rawJson: source });
      setReview({ preview: data, key: crypto.randomUUID() });
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  async function commit() {
    if (!review || busy || review.preview.ready === 0) return;
    setBusy(true);
    setError(null);
    try {
      // Retain this key if the acknowledgement is lost and the user retries.
      const { data } = await api.request<ImportResult>(collection + '/' + review.preview.previewId + '/commit',
        { method: 'POST', key: review.key });
      // A completed import belongs to the original project, even if the user navigated away.
      if (active.current) {
        onImported(`Imported ${data.imported} fixtures. Skipped ${data.skippedDuplicate} duplicate and ${data.skippedInvalid} invalid rows.`);
      }
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <>
    <div className="section-heading"><h1>Import JSON</h1></div>
    <Failure error={error} />
    <form className="panel form" onSubmit={inspect}>
      <div className="actions import-source">
        <label>Fixture file<input type="file" accept=".json,application/json" disabled={busy}
          onChange={async (event) => {
            const file = event.target.files?.[0];
            if (!file) return;
            setBusy(true);
            try { changeSource(await file.text()); }
            catch (failure) { setError(failure); }
            finally { setBusy(false); }
          }} /></label>
        <button type="button" disabled={busy} onClick={() => changeSource(example)}>Load example</button>
      </div>
      <label>Fixture bundle JSON<textarea className="code" rows={8} value={source} disabled={busy}
        onChange={(event) => changeSource(event.target.value)} /></label>
      <div className="actions"><button className="primary" disabled={busy || !source.trim()}>Preview import</button></div>
    </form>
    {preview && <section className="panel import-review" aria-labelledby="preview-heading">
      <div className="section-heading"><h2 id="preview-heading">Import preview</h2>
        <small>Expires at {new Date(preview.expiresAt).toLocaleTimeString()}</small>
      </div>
      <dl className="totals" aria-live="polite">
        {Object.entries({ Parsed: preview.parsed, Ready: preview.ready, Duplicates: preview.duplicate,
          Invalid: preview.invalid }).map(([name, count]) => <div key={name}><dt>{name}</dt><dd>{count}</dd></div>)}
      </dl>
      <table className="preview-table">
        <thead><tr><th scope="col">Row</th><th scope="col">Fixture</th><th scope="col">Result</th></tr></thead>
        <tbody>{preview.rows.map((row) => <tr key={row.rowIndex}>
          <td>{row.rowIndex + 1}</td>
          <td>{row.normalized?.name ?? '—'}</td>
          <td><span className="disposition" data-disposition={row.disposition}>{label[row.disposition]}</span>
            <Issues issues={row.issues} /></td>
        </tr>)}</tbody>
      </table>
      <div className="actions confirmation">
        <button className="primary" disabled={busy || !preview.ready} onClick={() => void commit()}>
          Import {preview.ready} {preview.ready === 1 ? 'fixture' : 'fixtures'}
        </button>
      </div>
    </section>}
  </>;
}
