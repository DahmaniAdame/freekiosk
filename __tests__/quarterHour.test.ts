import { getQuarterHour } from '../src/utils/quarterHour';

describe('getQuarterHour', () => {
  it('rounds down to the last 15 minutes', () => {
    expect(getQuarterHour(new Date(2026, 11, 28, 9, 14, 59)).label).toBe('09:00');
    expect(getQuarterHour(new Date(2026, 11, 28, 9, 15, 0)).label).toBe('09:15');
    expect(getQuarterHour(new Date(2026, 11, 28, 23, 59, 59)).label).toBe('23:45');
  });

  it('waits exactly until the next step', () => {
    expect(getQuarterHour(new Date(2026, 11, 28, 9, 15, 0)).msToNext).toBe(15 * 60 * 1000);
    expect(getQuarterHour(new Date(2026, 11, 28, 9, 29, 59, 500)).msToNext).toBe(500);
  });
});
