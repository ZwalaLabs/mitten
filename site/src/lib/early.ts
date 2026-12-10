// One pool of early-access links shared by every page that offers them (/hn, /reddit, /x).
export const EARLY_CAP = 20;
export const EARLY_PAGES = {
  hn: { name: 'Hacker News', greet: 'hey, Hacker News! thanks for stopping by.' },
  reddit: { name: 'Reddit', greet: 'hey, Reddit! thanks for stopping by.' },
  x: { name: 'X', greet: 'hey! glad you found me on X.' },
} as const;
export type EarlyPage = keyof typeof EARLY_PAGES;
