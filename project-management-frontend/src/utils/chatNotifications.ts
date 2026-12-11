export interface ChatNotification {
  id: number;
  type: string;
  content: string;
  senderId?: number;
  senderName?: string;
  timestamp: string;
  read: boolean;
  entityId?: number;
  entityType?: string;
  source: 'chat' | 'notification';
}

export interface NotificationState {
  notifications: ChatNotification[];
  chatUnreadCount: number;
  persistedUnreadCount: number;
  conversationUnreadCounts: Record<number, number>;
  readThrough: Record<number, number>;
}

export const emptyNotifications = (): NotificationState => ({
  notifications: [], chatUnreadCount: 0, persistedUnreadCount: 0, conversationUnreadCounts: {}, readThrough: {},
});

export const isChatNotification = (notification: Pick<ChatNotification, 'type' | 'entityType'>) =>
  notification.type === 'MESSAGE' || notification.type === 'NOTIFICATION' || notification.entityType === 'MESSAGE';

export function notificationKey(notification: ChatNotification): string {
  return isChatNotification(notification)
    ? `message:${notification.senderId}:${notification.entityId ?? notification.id}`
    : `notification:${notification.id}`;
}

export function normalizeNotification(event: any, source: ChatNotification['source']): ChatNotification {
  const chat = source === 'chat' || isChatNotification(event);
  return {
    id: event.id,
    type: chat ? 'MESSAGE' : event.type,
    content: event.content || `New message from ${event.senderName || 'a team member'}`,
    senderId: event.senderId,
    senderName: event.senderName,
    timestamp: event.timestamp || event.createdAt,
    read: event.read === true,
    entityId: chat && source === 'chat' ? event.id : event.entityId,
    entityType: chat ? 'MESSAGE' : event.entityType,
    source,
  };
}

function mergeNotifications(notifications: ChatNotification[]): ChatNotification[] {
  const merged = new Map<string, ChatNotification>();
  for (const notification of notifications) {
    const key = notificationKey(notification);
    const previous = merged.get(key);
    merged.set(key, previous ? {
      ...(notification.source === 'notification' ? notification : previous),
      read: previous.read || notification.read,
    } : notification);
  }
  return Array.from(merged.values()).sort((a, b) => new Date(b.timestamp).getTime() - new Date(a.timestamp).getTime());
}

export function notificationSnapshot(persisted: any[], messages: any[], persistedUnreadCount: number, chatUnreadCount: number): NotificationState {
  const notifications = mergeNotifications([
    ...persisted.map(event => normalizeNotification(event, 'notification')),
    ...messages.filter(message => !message.read).map(event => normalizeNotification(event, 'chat')),
  ]);
  const conversationUnreadCounts: Record<number, number> = {};
  for (const message of messages) {
    if (!message.read) conversationUnreadCounts[message.senderId] = (conversationUnreadCounts[message.senderId] || 0) + 1;
  }
  return { notifications, chatUnreadCount, persistedUnreadCount, conversationUnreadCounts, readThrough: {} };
}

export function receiveNotification(state: NotificationState, event: any, userId: number): NotificationState {
  if (event.type === 'UNREAD_COUNT') {
    return Number.isSafeInteger(event.count) && event.count >= 0 ? { ...state, chatUnreadCount: event.count } : state;
  }
  if (event.type === 'UNREAD_COUNT_UPDATE') {
    return Number.isSafeInteger(event.unreadCount) && event.unreadCount >= 0 ? { ...state, persistedUnreadCount: event.unreadCount } : state;
  }
  if (event.type === 'CONVERSATION_READ') {
    if (event.receiverId !== userId || !Number.isSafeInteger(event.senderId)) return state;
    const peer = event.senderId;
    const cleared = state.notifications.filter(item => !item.read && isChatNotification(item) && item.senderId === peer && item.source === 'notification').length;
    return {
      ...state,
      notifications: state.notifications.map(item => !item.read && isChatNotification(item) && item.senderId === peer ? { ...item, read: true } : item),
      chatUnreadCount: Math.max(0, state.chatUnreadCount - (state.conversationUnreadCounts[peer] || 0)),
      persistedUnreadCount: Math.max(0, state.persistedUnreadCount - cleared),
      conversationUnreadCounts: { ...state.conversationUnreadCounts, [peer]: 0 },
      readThrough: { ...state.readThrough, [peer]: new Date(event.timestamp || Date.now()).getTime() },
    };
  }
  if (!event.type || !event.content || !Number.isSafeInteger(event.id)) return state;
  const notification = normalizeNotification(event, event.type === 'NOTIFICATION' ? 'chat' : 'notification');
  if (isChatNotification(notification)) {
    if (event.receiverId !== undefined && event.receiverId !== userId) return state;
    if (notification.read) return state;
    const readThrough = state.readThrough[notification.senderId!];
    if (readThrough && new Date(notification.timestamp).getTime() <= readThrough) return state;
  }
  const duplicate = state.notifications.some(item => notificationKey(item) === notificationKey(notification));
  return {
    ...state,
    notifications: mergeNotifications([notification, ...state.notifications]),
    conversationUnreadCounts: !duplicate && isChatNotification(notification) && notification.senderId !== undefined ? {
      ...state.conversationUnreadCounts, [notification.senderId]: (state.conversationUnreadCounts[notification.senderId] || 0) + 1,
    } : state.conversationUnreadCounts,
  };
}

export function notificationBadgeCount(state: NotificationState): number {
  const persistedChatCount = state.notifications.filter(item => item.source === 'notification' && !item.read && isChatNotification(item)).length;
  return state.chatUnreadCount + Math.max(0, state.persistedUnreadCount - persistedChatCount);
}
