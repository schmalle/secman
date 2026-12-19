import { createContext } from 'react';

/** True inside the "Unowned" tab: the repository view then starts with the unowned filter on. */
export const UnownedOnlyContext = createContext<boolean>(false);
