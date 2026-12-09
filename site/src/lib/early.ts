// One pool of early-access links shared by every page that offers them (/hn, /reddit).
export const EARLY_CAP = 20;
export const EARLY_PAGES = {
  hn: { name: 'Hacker News' },
  reddit: { name: 'Reddit' },
} as const;
export type EarlyPage = keyof typeof EARLY_PAGES;
