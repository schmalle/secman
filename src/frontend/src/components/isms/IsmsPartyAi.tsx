import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { PartySuggestion, PartySuggestionsDto } from '../../services/ismsService';
import { aiMissingSettings, aiUsable, toggleId } from './ismsAiLogic';
import { Field, Flash, Modal, useAction, useLoad } from './IsmsShared';

/** The model's proposals with one checkbox each; `selected` holds list positions. */
function Suggestions({ parties, selected, onToggle }: { parties: PartySuggestion[]; selected: number[]; onToggle: (index: number) => void }) {
  if (parties.length === 0) return <div className="small text-muted">No further interested parties proposed.</div>;
  return (
    <ul className="list-group">
      {parties.map((party, index) => (
        <li key={party.name} className="list-group-item">
          <div className="form-check">
            <input id={`sug-${index}`} type="checkbox" className="form-check-input" title="Tick to add this party to your register."
              checked={selected.includes(index)} onChange={() => onToggle(index)} />
            <label htmlFor={`sug-${index}`} className="form-check-label fw-semibold">
              {party.name} <span className="badge bg-light text-dark border">{party.category.toLowerCase()}</span>
            </label>
          </div>
          <div className="small ms-4">{party.requirements}</div>
          {party.addressedBy && <div className="small ms-4 text-muted">Addressed by: {party.addressedBy}</div>}
          {party.reason && <div className="small ms-4 text-muted">Why: {party.reason}</div>}
        </li>
      ))}
    </ul>
  );
}

/** Describe the organisation, read the AI's review, then add the proposals you agree with. */
function SuggestModal({ onClose, onAdded }: { onClose: () => void; onAdded: () => void }) {
  const status = useLoad(() => ismsApi.aiStatus(), []);
  const [description, setDescription] = useState('');
  const [result, setResult] = useState<PartySuggestionsDto | null>(null);
  const [selected, setSelected] = useState<number[]>([]);
  const act = useAction();
  const usable = aiUsable(status.data);

  const suggest = () => act.run(async () => {
    const answer = await ismsApi.aiSuggestParties(description.trim());
    setResult(answer);
    setSelected(answer.parties.map((_, index) => index));
  });
  const add = async () => {
    const chosen = result?.parties.filter((_, index) => selected.includes(index)) ?? [];
    const added = await act.run(async () => {
      for (const { name, category, requirements, addressedBy } of chosen) {
        await ismsApi.createInterestedParty({ name, category, requirements: requirements ?? '', addressedBy: addressedBy ?? '', inScope: true });
      }
    });
    onAdded();
    if (added) onClose();
  };

  return (
    <Modal size="lg" title="AI support: interested parties" onClose={onClose}
      footer={<>
        <button className="btn btn-outline-secondary" onClick={onClose} disabled={act.busy}>Cancel</button>
        <button className="btn btn-outline-primary" onClick={suggest} disabled={act.busy || !usable || !description.trim()}>
          {act.busy ? 'Working...' : 'Review and suggest'}
        </button>
        <button className="btn btn-primary" onClick={add} disabled={act.busy || selected.length === 0}>Add selected ({selected.length})</button>
      </>}>
      {status.data && !usable && (
        <div className="alert alert-warning">AI assistance is not available. An administrator has to set {aiMissingSettings(status.data).join(' and ')}.</div>
      )}
      <Flash error={act.error || status.error} />
      <Field label="Describe your organisation" help="Industry, services, locations, kinds of data you process, important customers and suppliers. The more specific, the better the suggestions.">
        <textarea className="form-control" rows={5} maxLength={4000} value={description} onChange={(e) => setDescription(e.target.value)} />
      </Field>
      <div className="small text-muted mb-3">
        Your description, the scope statement and the recorded parties are sent to the AI service (OpenRouter). Do not enter anything confidential.
        Nothing is saved until you add it.
      </div>
      {result && (
        <>
          <div className="alert alert-info" style={{ whiteSpace: 'pre-wrap' }}><strong>Review</strong><br />{result.review}</div>
          <Suggestions parties={result.parties} selected={selected} onToggle={(index) => setSelected((current) => toggleId(current, index))} />
        </>
      )}
    </Modal>
  );
}

/** Button plus dialog; `onAdded` reloads the register. */
export function PartyAiSupport({ onAdded }: { onAdded: () => void }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button className="btn btn-outline-primary btn-sm" onClick={() => setOpen(true)}
        title="Describe your organisation; the AI reviews it and proposes interested parties for you to pick from.">
        <i className="bi bi-stars me-1"></i>AI suggest
      </button>
      {open && <SuggestModal onClose={() => setOpen(false)} onAdded={onAdded} />}
    </>
  );
}
