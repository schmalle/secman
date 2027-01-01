import React, { useEffect, useRef, useState } from 'react';

interface Props {
  value: string;
  placeholder: string;
  onCommit: (value: string) => void;
  /** Returns null while the text is not yet a valid filter. */
  normalize?: (input: string) => string | null;
  id?: string;
}

/** Text filter that keeps its draft and commits 300 ms after typing, only when the result is valid or empty. */
export default function IntegrationFilterInput({ value, placeholder, onCommit, normalize = input => input.trim(), id }: Props) {
  const [draft, setDraft] = useState(value);
  const committed = useRef(value);
  useEffect(() => {
    if (value === committed.current) return;
    committed.current = value;
    setDraft(value);
  }, [value]);
  useEffect(() => {
    const next = normalize(draft);
    if (next === null || next === committed.current) return;
    const timer = setTimeout(() => { committed.current = next; onCommit(next); }, 300);
    return () => clearTimeout(timer);
  }, [draft]);
  return <input id={id} className="form-control form-control-sm" value={draft} placeholder={placeholder} onChange={e => setDraft(e.target.value)} />;
}
