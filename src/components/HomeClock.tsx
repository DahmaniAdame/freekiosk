import React, { useEffect, useState } from 'react';
import { AppState, NativeModules, StyleSheet, Text, View } from 'react-native';
import MaterialCommunityIcons from 'react-native-vector-icons/MaterialCommunityIcons';
import { getBatteryIconName } from './StatusBar';
import { getQuarterHour } from '../utils/quarterHour';

const { SystemInfoModule } = NativeModules;

/** Time and battery above the home grid. Both change only on the quarter hour, so the screen stays calm. */
const HomeClock: React.FC = () => {
  const [time, setTime] = useState(() => getQuarterHour(new Date()).label);
  const [battery, setBattery] = useState<{ level: number; isCharging: boolean } | null>(null);

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    let shown = '';
    let active = true;

    const update = () => {
      clearTimeout(timer);
      const { label, msToNext } = getQuarterHour(new Date());
      timer = setTimeout(update, msToNext);
      if (label === shown) return;
      shown = label;
      setTime(label);
      SystemInfoModule?.getSystemInfo?.()
        .then((info: { battery?: { level: number; isCharging: boolean } }) => {
          // A wall screen has no battery and reports a negative level.
          if (active && info?.battery && info.battery.level >= 0) setBattery(info.battery);
        })
        .catch((error: unknown) => console.warn('[HomeClock] Battery unavailable:', error));
    };

    update();
    // Timers stop while another app covers the grid.
    const subscription = AppState.addEventListener('change', state => {
      if (state === 'active') update();
    });
    return () => {
      active = false;
      clearTimeout(timer);
      subscription.remove();
    };
  }, []);

  return (
    <View style={styles.pill} pointerEvents="none">
      <Text style={styles.text}>{time}</Text>
      {battery && (
        <View style={styles.battery}>
          <MaterialCommunityIcons
            name={getBatteryIconName(battery.level, battery.isCharging)}
            size={24}
            color="#fff"
          />
          <Text style={styles.text}>{battery.level}%</Text>
        </View>
      )}
    </View>
  );
};

const styles = StyleSheet.create({
  pill: {
    alignSelf: 'center',
    flexDirection: 'row',
    alignItems: 'center',
    gap: 16,
    marginTop: 12,
    paddingHorizontal: 20,
    paddingVertical: 8,
    borderRadius: 24,
    backgroundColor: 'rgba(0, 0, 0, 0.45)',
  },
  battery: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
  },
  text: {
    color: '#fff',
    fontSize: 24,
    fontWeight: '600',
  },
});

export default HomeClock;
