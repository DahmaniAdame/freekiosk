const QUARTER_MS = 15 * 60 * 1000;

/** Local time rounded down to 15 minutes, as HH:MM, and the wait until the next step. */
export const getQuarterHour = (now: Date): { label: string; msToNext: number } => {
  const minutes = now.getMinutes() - (now.getMinutes() % 15);
  const elapsed = ((now.getMinutes() % 15) * 60 + now.getSeconds()) * 1000 + now.getMilliseconds();
  const pad = (value: number) => value.toString().padStart(2, '0');
  return { label: `${pad(now.getHours())}:${pad(minutes)}`, msToNext: QUARTER_MS - elapsed };
};
