import { useEffect, useState } from 'react';

/** Search box state; the trimmed value follows 300 ms after typing and resets the page. */
export function useDebouncedSearch(onChange: () => void) {
  const [searchInput, setSearchInput] = useState('');
  const [search, setSearch] = useState('');
  useEffect(() => {
    const timer = setTimeout(() => {
      onChange();
      setSearch(searchInput.trim());
    }, 300);
    return () => clearTimeout(timer);
  }, [searchInput]);
  return { searchInput, setSearchInput, search };
}
