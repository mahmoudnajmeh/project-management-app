import { useSyncExternalStore } from 'react';
import { Volume2 } from 'lucide-react';
import {
  enableNotificationAudio, isNotificationAudioBlocked, subscribeToNotificationAudio,
} from '../../utils/notificationSound';

const NotificationSoundUnlock = () => {
  const blocked = useSyncExternalStore(subscribeToNotificationAudio, isNotificationAudioBlocked, () => false);
  if (!blocked) return null;
  return (
    <button type="button" onClick={enableNotificationAudio}
      aria-label="Enable notification sounds"
      title="Your browser requires a click to enable notification sounds"
      className="inline-flex items-center gap-1 rounded-md p-2 text-sm text-primary-600 hover:bg-gray-100 dark:text-primary-400 dark:hover:bg-gray-800">
      <Volume2 className="h-5 w-5" />
      <span className="hidden sm:inline">Enable sounds</span>
    </button>
  );
};

export default NotificationSoundUnlock;
