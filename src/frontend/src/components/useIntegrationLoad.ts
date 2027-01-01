import { useEffect, useState } from 'react';

interface Loaded<T> { scope: string; data: T | null; error: string }

/**
 * Loads again whenever [scope] or [revision] changes and drops the answer of a superseded request.
 * A new [revision] keeps the shown data until the answer arrives; another [scope] never shows it.
 */
export function useIntegrationLoad<T>(load: () => Promise<T>, scope: string, revision = 0) {
  const [state, setState] = useState<Loaded<T> | null>(null);
  useEffect(() => {
    let active = true;
    load()
      .then(data => { if (active) setState({ scope, data, error: '' }); })
      .catch(err => { if (active) setState(previous => ({
        scope, data: previous?.scope === scope ? previous.data : null,
        error: err instanceof Error ? err.message : 'Could not load data.',
      })); });
    return () => { active = false; };
  }, [scope, revision]);
  const current = state?.scope === scope ? state : null;
  return { data: current?.data ?? null, error: current?.error ?? '', loading: !current };
}
