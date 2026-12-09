import { useLayoutEffect } from 'react';
import { usePersistentState } from '../../hooks/usePersistentState';
import { oneOf } from '../../utils/uiPreferences';

export default function ThemeSync() {
  const [theme] = usePersistentState<string>('appearance.theme', 'dark', oneOf(['dark', 'light']));
  useLayoutEffect(() => {
    document.documentElement.classList.toggle('dark', theme === 'dark');
    document.documentElement.style.colorScheme = theme;
  }, [theme]);
  return null;
}
