// One pool of early-access links shared by every page that offers them (/hn, /reddit, /x, /ef).
export const EARLY_CAP = 20;
export const LINK_DAYS = 14;
export const EARLY_PAGES = {
  hn: { name: 'Hacker News', greet: 'hey, Hacker News! thanks for stopping by.' },
  reddit: { name: 'Reddit', greet: 'hey, Reddit! thanks for stopping by.' },
  x: { name: 'X', greet: 'hey! glad you found me on X.' },
  ef: { name: 'EF', greet: 'hey, EF! thanks for watching.' },
} as const;
export type EarlyPage = keyof typeof EARLY_PAGES;
