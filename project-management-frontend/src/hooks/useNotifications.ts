import { useCallback, useEffect, useRef, useState } from 'react';
import { useAuth } from './useAuth';
import { useChat } from './useChat';
import { chatApi } from '../api/chat';
import { notificationApi } from '../api/notifications';
import { createNotificationSoundSession } from '../utils/notificationSound';
import {
  emptyNotifications, isChatNotification, notificationBadgeCount, notificationKey,
  notificationSnapshot, receiveNotification, type ChatNotification,
} from '../utils/chatNotifications';

export const useNotifications = () => {
  const { user } = useAuth();
  const userId = user?.id;
  const [state, setState] = useState(emptyNotifications);
  const generation = useRef(0);
  const eventRevision = useRef(0);
  const latestUserId = useRef(userId);
  latestUserId.current = userId;
  const fetching = useRef(false);
  const rerun = useRef(false);
  const soundSession = useRef<ReturnType<typeof createNotificationSoundSession> | null>(null);

  useEffect(() => {
    if (!userId) return;
    const session = createNotificationSoundSession(userId);
    soundSession.current = session;
    return () => {
      session.dispose();
      if (soundSession.current === session) soundSession.current = null;
    };
  }, [userId]);

  const reconcile = useCallback(async () => {
    if (!userId || latestUserId.current !== userId) return;
    if (fetching.current) { rerun.current = true; return; }
    fetching.current = true;
    const request = generation.current;
    try {
      do {
        rerun.current = false;
        const revision = eventRevision.current;
        const [persisted, messages, persistedCount, chatCount] = await Promise.all([
          notificationApi.getNotifications(), chatApi.getUnreadMessages(userId),
          notificationApi.getUnreadCount(), chatApi.getUnreadCount(userId),
        ]);
        if (request !== generation.current || latestUserId.current !== userId) return;
        if (revision !== eventRevision.current) { rerun.current = true; continue; }
        const snapshot = notificationSnapshot(persisted.data || [], messages.data || [], persistedCount.data || 0, chatCount.data || 0);
        soundSession.current?.remember(snapshot.notifications);
        setState(previous => ({ ...snapshot, readThrough: previous.readThrough }));
      } while (rerun.current);
    } catch (error) {
      console.error('Error reconciling notifications:', error);
    } finally {
      if (request === generation.current) fetching.current = false;
    }
  }, [userId]);

  const { isConnected, connectionVersion } = useChat({
    onNotification: event => {
      if (!userId || latestUserId.current !== userId) return;
      eventRevision.current++;
      setState(previous => receiveNotification(previous, event, userId));
      if (soundSession.current?.userId === userId) soundSession.current.receive(event);
    },
  });

  useEffect(() => {
    generation.current++;
    fetching.current = false;
    eventRevision.current = 0;
    setState(emptyNotifications());
    void reconcile();
    return () => { generation.current++; };
  }, [userId, reconcile]);

  useEffect(() => {
    if (isConnected) void reconcile();
  }, [isConnected, connectionVersion, reconcile]);

  const markNotificationAsRead = async (notification: ChatNotification) => {
    if (!userId || notification.read) return;
    try {
      if (isChatNotification(notification) && notification.senderId !== undefined) {
        await chatApi.markAsRead(userId, notification.senderId);
        eventRevision.current++;
        setState(previous => receiveNotification(previous, {
          type: 'CONVERSATION_READ', senderId: notification.senderId, receiverId: userId, timestamp: new Date().toISOString(),
        }, userId));
      } else {
        await notificationApi.markAsRead(notification.id);
        eventRevision.current++;
        setState(previous => ({
          ...previous,
          notifications: previous.notifications.map(item => notificationKey(item) === notificationKey(notification) ? { ...item, read: true } : item),
        }));
      }
      await reconcile();
    } catch (error) {
      console.error('Error marking notification as read:', error);
    }
  };

  const markAllAsRead = async () => {
    if (!userId) return;
    try {
      const unread = await chatApi.getUnreadMessages(userId);
      const peers = new Set<number>(unread.data.filter((message: any) => !message.read).map((message: any) => message.senderId));
      await Promise.all([notificationApi.markAllAsRead(), ...Array.from(peers, peer => chatApi.markAsRead(userId, peer))]);
      eventRevision.current++;
      await reconcile();
    } catch (error) {
      console.error('Error marking all notifications as read:', error);
      await reconcile();
    }
  };

  const clearAllNotifications = async () => {
    if (!userId) return;
    try {
      const unread = await chatApi.getUnreadMessages(userId);
      const peers = new Set<number>(unread.data.filter((message: any) => !message.read).map((message: any) => message.senderId));
      await Promise.all(Array.from(peers, peer => chatApi.markAsRead(userId, peer)));
      await notificationApi.deleteAllNotifications();
      eventRevision.current++;
      setState(previous => ({ ...previous, notifications: previous.notifications.filter(item => item.source === 'chat'), persistedUnreadCount: 0 }));
      await reconcile();
    } catch (error) {
      console.error('Error clearing notifications:', error);
    }
  };

  return {
    notifications: state.notifications, unreadCount: notificationBadgeCount(state),
    chatUnreadCount: state.chatUnreadCount, persistedUnreadCount: state.persistedUnreadCount,
    conversationUnreadCounts: state.conversationUnreadCounts,
    markNotificationAsRead, markAllAsRead, clearAllNotifications, reconcile,
  };
};
