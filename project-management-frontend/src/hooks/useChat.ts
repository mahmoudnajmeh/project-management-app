import { useEffect, useRef, useState, useCallback } from 'react';
import SockJS from 'sockjs-client';
import { Client } from '@stomp/stompjs';
import { useAuth } from './useAuth';
import { connectPresence, disconnectPresence } from '../api/presence';
import { chatApi } from '../api/chat';

export interface ChatMessage {
  id?: number;
  type: string;
  content: string;
  senderId: number;
  senderName: string;
  senderAvatar?: string;
  receiverId?: number;
  roomId?: number;
  timestamp: string;
  read: boolean;
  entityId?: number;
  entityType?: string;
}

interface UseChatProps {
  receiverId?: number;
  conversationOpen?: boolean;
  onMessageReceived?: (message: ChatMessage) => void;
  onNotification?: (notification: any) => void;
}

interface Consumer {
  userId: number;
  connected: (connected: boolean) => void;
  message: (message: ChatMessage) => void;
  notification: (notification: any) => void;
  foreground: () => void;
}

let sharedClient: Client | null = null;
let connectedUserId: number | undefined;
const consumers = new Set<Consumer>();
const views = new Map<Consumer, number>();
let publishedPeer: number | null | undefined;
let renewal: ReturnType<typeof setInterval> | null = null;
let removeViewListeners: (() => void) | null = null;
let pageExited = false;

function foregroundPeer(): number | undefined {
  if (pageExited || typeof document === 'undefined' || document.visibilityState !== 'visible' || !document.hasFocus()) return;
  return Array.from(views.entries()).filter(([consumer]) => consumer.userId === connectedUserId).at(-1)?.[1];
}

function isViewing(consumer: Consumer, peerId?: number): boolean {
  return !!sharedClient?.connected && consumer.userId === connectedUserId
    && !!peerId && publishedPeer === peerId && foregroundPeer() === peerId && views.get(consumer) === peerId;
}

function stopRenewal() {
  if (renewal !== null) clearInterval(renewal);
  renewal = null;
}

function publishView(forceInactive = false, renew = false) {
  const peer = forceInactive ? undefined : foregroundPeer();
  if (!sharedClient?.connected || !localStorage.getItem('token')) {
    publishedPeer = undefined;
    stopRenewal();
    return;
  }
  if (renew || publishedPeer !== (peer ?? null)) {
    sharedClient.publish({ destination: '/app/chat.view', body: JSON.stringify(peer ? { receiverId: peer, active: true } : { active: false }) });
    const changed = publishedPeer !== peer;
    publishedPeer = peer ?? null;
    if (peer && changed) {
      for (const consumer of consumers) if (isViewing(consumer, peer)) consumer.foreground();
    }
  }
  if (!peer) stopRenewal();
  else if (renewal === null) renewal = setInterval(() => publishView(false, true), 15000);
}

function installViewListeners() {
  if (removeViewListeners || typeof document === 'undefined') return;
  const focus = () => { pageExited = false; publishView(false, true); };
  const blur = () => publishView(true, true);
  const visibility = () => publishView(document.visibilityState !== 'visible', true);
  const exit = () => { pageExited = true; publishView(true, true); };
  window.addEventListener('focus', focus);
  window.addEventListener('blur', blur);
  window.addEventListener('pagehide', exit);
  window.addEventListener('beforeunload', exit);
  window.addEventListener('pageshow', focus);
  document.addEventListener('visibilitychange', visibility);
  removeViewListeners = () => {
    window.removeEventListener('focus', focus);
    window.removeEventListener('blur', blur);
    window.removeEventListener('pagehide', exit);
    window.removeEventListener('beforeunload', exit);
    window.removeEventListener('pageshow', focus);
    document.removeEventListener('visibilitychange', visibility);
    removeViewListeners = null;
    pageExited = false;
  };
}

function connectShared(userId: number) {
  if (!localStorage.getItem('token') || !Array.from(consumers).some(consumer => consumer.userId === userId)) return;
  if (sharedClient && connectedUserId === userId && (sharedClient.active || sharedClient.connected)) return;
  if (sharedClient) {
    disconnectPresence(sharedClient);
    void sharedClient.deactivate();
    stopRenewal();
  }
  connectedUserId = userId;
  const client = new Client({
    webSocketFactory: () => new SockJS('http://localhost:8080/ws'),
    reconnectDelay: 5000,
    heartbeatIncoming: 10000,
    heartbeatOutgoing: 10000,
    beforeConnect: () => {
      const token = localStorage.getItem('token');
      if (!token || !Array.from(consumers).some(consumer => consumer.userId === userId)) {
        void client.deactivate();
        return;
      }
      client.connectHeaders = { Authorization: `Bearer ${token}` };
    },
    onConnect: () => {
      if (sharedClient !== client || !localStorage.getItem('token')) return;
      const subscribe = (destination: string, receive: (consumer: Consumer, message: any) => void) => {
        client.subscribe(destination, frame => {
          if (sharedClient !== client || !client.connected) return;
          try {
            const message = JSON.parse(frame.body);
            if (!message || typeof message.type !== 'string') return;
            for (const consumer of consumers) if (consumer.userId === userId) receive(consumer, message);
          } catch (error) {
            console.error('Failed to process chat event:', error);
          }
        });
      };
      subscribe('/user/queue/messages', (consumer, message) => consumer.message(message));
      subscribe('/user/queue/typing', (consumer, message) => consumer.message(message));
      subscribe('/user/queue/read', (consumer, message) => consumer.message(message));
      subscribe('/user/queue/notifications', (consumer, message) => consumer.notification(message));
      client.subscribe('/user/queue/errors', frame => console.error('Chat server error:', frame.body));
      connectPresence(client);
      for (const consumer of consumers) if (consumer.userId === userId) consumer.connected(true);
      publishedPeer = undefined;
      publishView();
    },
    onWebSocketClose: () => connectionClosed(client),
    onDisconnect: () => connectionClosed(client),
    onStompError: () => { connectionClosed(client); client.forceDisconnect(); },
    onWebSocketError: () => connectionClosed(client),
  });
  sharedClient = client;
  client.activate();
}

function connectionClosed(client: Client) {
  disconnectPresence(client);
  if (sharedClient !== client) return;
  publishedPeer = undefined;
  stopRenewal();
  for (const consumer of consumers) if (consumer.userId === connectedUserId) consumer.connected(false);
}

function mergeMessage(messages: ChatMessage[], message: ChatMessage): ChatMessage[] {
  const index = messages.findIndex(existing => message.id !== undefined && existing.id === message.id
    || existing.id === undefined && existing.senderId === message.senderId && existing.receiverId === message.receiverId
    && existing.content === message.content && Math.abs(new Date(existing.timestamp).getTime() - new Date(message.timestamp).getTime()) < 5000);
  if (index < 0) return [...messages, message];
  return messages.map((existing, i) => i === index ? { ...existing, ...message, read: existing.read || message.read } : existing);
}

export const useChat = ({ receiverId, conversationOpen = false, onMessageReceived, onNotification }: UseChatProps = {}) => {
  const { user } = useAuth();
  const userId = user?.id;
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [isConnected, setIsConnected] = useState(sharedClient?.connected && connectedUserId === userId || false);
  const [connectionVersion, setConnectionVersion] = useState(0);
  const [isLoadingMessages, setIsLoadingMessages] = useState(false);
  const [typingUsers, setTypingUsers] = useState<number[]>([]);
  const current = useRef({ user, receiverId, conversationOpen, onMessageReceived, onNotification });
  current.current = { user, receiverId, conversationOpen, onMessageReceived, onNotification };
  const consumerRef = useRef<Consumer | null>(null);
  const historyRequest = useRef(0);
  const mounted = useRef(false);
  const outgoingReadThrough = useRef(new Map<number, number>());
  const incomingReadThrough = useRef(new Map<number, number>());

  const applyReadState = (message: ChatMessage): ChatMessage => {
    const reader = current.current.user?.id;
    const through = message.senderId === reader ? outgoingReadThrough.current.get(message.receiverId!)
      : message.receiverId === reader ? incomingReadThrough.current.get(message.senderId) : undefined;
    return through !== undefined && new Date(message.timestamp).getTime() <= through ? { ...message, read: true } : message;
  };
  const typingTimers = useRef(new Map<number, ReturnType<typeof setTimeout>>());

  const loadExistingMessages = useCallback(async () => {
    const { user: reader, receiverId: peer } = current.current;
    if (!reader || !peer) return;
    const request = ++historyRequest.current;
    setIsLoadingMessages(true);
    try {
      const response = await chatApi.getConversation(reader.id, peer);
      if (!mounted.current || request !== historyRequest.current || current.current.receiverId !== peer || current.current.user?.id !== reader.id) return;
      const history: ChatMessage[] = Array.isArray(response.data) ? response.data : [];
      const foreground = !!consumerRef.current && isViewing(consumerRef.current, peer);
      setMessages(previous => previous.reduce(mergeMessage, history).map(applyReadState).map(message =>
        foreground && message.senderId === peer && message.receiverId === reader.id ? { ...message, read: true } : message
      ));
    } catch (error) {
      console.error('Error loading conversation:', error);
    } finally {
      if (mounted.current && request === historyRequest.current) setIsLoadingMessages(false);
    }
  }, []);

  const markAsRead = useCallback(() => {
    const { user: reader, receiverId: peer } = current.current;
    if (!reader || !consumerRef.current || !isViewing(consumerRef.current, peer)) return;
    sharedClient!.publish({ destination: '/app/chat.read', body: JSON.stringify({ receiverId: peer, type: 'READ_RECEIPT', read: true }) });
    setMessages(previous => previous.map(message => message.senderId === peer && message.receiverId === reader.id ? { ...message, read: true } : message));
  }, []);

  useEffect(() => {
    mounted.current = true;
    if (!userId || !localStorage.getItem('token')) return () => { mounted.current = false; };
    outgoingReadThrough.current.clear();
    incomingReadThrough.current.clear();
    const consumer: Consumer = {
      userId,
      connected: connected => {
        if (!mounted.current) return;
        setIsConnected(connected);
        if (connected) {
          setConnectionVersion(version => version + 1);
          void loadExistingMessages();
        }
      },
      foreground: () => {
        const peer = current.current.receiverId;
        setMessages(previous => previous.map(message => message.senderId === peer && message.receiverId === userId ? { ...message, read: true } : message));
      },
      notification: notification => {
        if (notification.type === 'CONVERSATION_READ' && notification.receiverId === userId) {
          incomingReadThrough.current.set(notification.senderId, new Date(notification.timestamp || Date.now()).getTime());
          setMessages(previous => previous.map(message => message.senderId === notification.senderId && message.receiverId === userId ? { ...message, read: true } : message));
        }
        current.current.onNotification?.(notification);
      },
      message: message => {
        const peer = current.current.receiverId;
        if (message.type === 'READ_RECEIPT') {
          if (message.receiverId !== userId || message.read !== true) return;
          outgoingReadThrough.current.set(message.senderId, new Date(message.timestamp || Date.now()).getTime());
          setMessages(previous => previous.map(existing => existing.senderId === userId && existing.receiverId === message.senderId ? { ...existing, read: true } : existing));
          return;
        }
        if (message.type === 'TYPING') {
          if (message.senderId !== peer) return;
          setTypingUsers(previous => previous.includes(message.senderId) ? previous : [...previous, message.senderId]);
          const oldTimer = typingTimers.current.get(message.senderId);
          if (oldTimer !== undefined) clearTimeout(oldTimer);
          typingTimers.current.set(message.senderId, setTimeout(() => {
            setTypingUsers(previous => previous.filter(id => id !== message.senderId));
            typingTimers.current.delete(message.senderId);
          }, 3000));
          return;
        }
        if (message.type !== 'CHAT') return;
        const inConversation = message.senderId === peer && message.receiverId === userId || message.senderId === userId && message.receiverId === peer;
        if (inConversation) {
          const reading = isViewing(consumer, peer) && message.receiverId === userId;
          setMessages(previous => mergeMessage(previous, reading ? { ...message, read: true } : applyReadState(message)));
          if (reading && !message.read) markAsRead();
        }
        current.current.onMessageReceived?.(message);
      },
    };
    consumerRef.current = consumer;
    consumers.add(consumer);
    installViewListeners();
    if (sharedClient?.connected && connectedUserId === userId) consumer.connected(true);
    const timer = setTimeout(() => connectShared(userId), 100);
    return () => {
      mounted.current = false;
      historyRequest.current++;
      clearTimeout(timer);
      for (const timer of typingTimers.current.values()) clearTimeout(timer);
      typingTimers.current.clear();
      views.delete(consumer);
      consumers.delete(consumer);
      publishView();
      consumerRef.current = null;
      queueMicrotask(() => {
        if (consumers.size) return;
        stopRenewal();
        removeViewListeners?.();
        const client = sharedClient;
        sharedClient = null;
        connectedUserId = undefined;
        publishedPeer = undefined;
        disconnectPresence();
        void client?.deactivate();
      });
    };
  }, [userId, loadExistingMessages, markAsRead]);

  useEffect(() => {
    setMessages([]);
    setTypingUsers([]);
    historyRequest.current++;
    if (conversationOpen) void loadExistingMessages();
    else setIsLoadingMessages(false);
    const consumer = consumerRef.current;
    if (!consumer) return;
    if (receiverId && conversationOpen) views.set(consumer, receiverId);
    else views.delete(consumer);
    publishView();
  }, [userId, receiverId, conversationOpen, loadExistingMessages]);

  const connect = useCallback(() => { if (userId) connectShared(userId); }, [userId]);
  const disconnect = useCallback(() => {
    if (consumerRef.current) views.delete(consumerRef.current);
    publishView();
  }, []);

  const sendMessage = useCallback(async (message: Omit<ChatMessage, 'timestamp'>) => {
    const { user: sender, receiverId: peer } = current.current;
    if (!sender || !peer || !sharedClient?.connected || connectedUserId !== sender.id) return false;
    const outgoing: ChatMessage = { ...message, senderId: sender.id, receiverId: peer, timestamp: new Date().toISOString(), read: false };
    try {
      sharedClient.publish({ destination: '/app/chat.send', body: JSON.stringify(outgoing), headers: { 'content-type': 'application/json' } });
      setMessages(previous => mergeMessage(previous, outgoing));
      return true;
    } catch (error) {
      console.error('Error sending message:', error);
      return false;
    }
  }, []);

  const sendTyping = useCallback(() => {
    const { user: sender, receiverId: peer } = current.current;
    if (!sender || !peer || !sharedClient?.connected || connectedUserId !== sender.id) return;
    sharedClient.publish({ destination: '/app/chat.typing', body: JSON.stringify({ type: 'TYPING', receiverId: peer, senderId: sender.id, senderName: sender.username, content: '', read: true }) });
  }, []);

  return { messages, sendMessage, sendTyping, markAsRead, isConnected, connectionVersion, isLoadingMessages, typingUsers, loadExistingMessages, connect, disconnect };
};
