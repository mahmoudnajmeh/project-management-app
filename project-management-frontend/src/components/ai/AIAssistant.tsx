import { usePersistentState } from '../../hooks/usePersistentState';
import { useProgressiveText } from '../../hooks/useProgressiveText';
import React, { useState, useRef, useEffect, useLayoutEffect, useCallback } from 'react';
import { Bot, Send, Loader2 } from 'lucide-react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import api from '../../api/api';
import Button from '../common/Button';
import Modal from '../common/Modal';
import ProfilePicture from '../profile/ProfilePicture';
import { useToast } from '../../hooks/useToast';

interface ChatMessage {
  role: 'USER' | 'ASSISTANT';
  content: string;
  createdAt?: string;
}

interface Conversation {
  id: string | number;
  title: string;
  createdAt: string;
  messages: ChatMessage[];
}

const AIAssistant: React.FC = () => {
  const [isOpen, setIsOpen] = usePersistentState('ai.open', false);
  const [question, setQuestion] = useState('');
  const [conversations, setConversations] = useState<Conversation[]>([]);
  const [activeConversation, setActiveConversation] = useState<Conversation | null>(null);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [pendingMessages, setPendingMessages] = useState<ChatMessage[]>([]);
  const [historyStatus, setHistoryStatus] = useState<'idle' | 'loading' | 'ready' | 'error'>('idle');
  const [isLoading, setIsLoading] = useState(false);
  const [isAsking, setIsAsking] = useState(false);
  const [revealingMessage, setRevealingMessage] = useState<ChatMessage | null>(null);
  const { text: visibleAnswer, isRevealing } = useProgressiveText(revealingMessage?.content ?? null, revealingMessage);
  const busyRef = useRef(false);
  const openRef = useRef(isOpen);
  openRef.current = isOpen;
  const { error, success } = useToast();
  const chatRef = useRef<HTMLDivElement>(null);
  const followBottomRef = useRef(true);

  useLayoutEffect(() => {
    if (isOpen && followBottomRef.current && chatRef.current) {
      chatRef.current.scrollTop = chatRef.current.scrollHeight;
    }
  }, [messages, isOpen, visibleAnswer, isAsking, isLoading, pendingMessages.length]);

  const loadHistory = useCallback(async () => {
    if (busyRef.current) return;
    busyRef.current = true;
    setHistoryStatus('loading');
    try {
      const { data } = await api.get<Conversation[]>('/ai/conversations');
      const sorted = [...data].sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt));
      const latest = sorted[0];
      const restored = latest
        ? (await api.get<Conversation>(`/ai/conversations/${latest.id}`)).data
        : null;
      setConversations(sorted);
      setActiveConversation(restored);
      setRevealingMessage(null);
      followBottomRef.current = true;
      setMessages(restored?.messages ?? []);
      setHistoryStatus('ready');
    } catch (err) {
      console.error('Failed to load AI history:', err);
      setHistoryStatus('error');
      error('Failed to load conversation history');
    } finally {
      busyRef.current = false;
    }
  }, [error]);

  useEffect(() => {
    if (isOpen && historyStatus === 'idle') void loadHistory();
  }, [isOpen, historyStatus, loadHistory]);

  const saveMessages = async (newMessages: ChatMessage[]) => {
    const payload = newMessages.map(({ role, content }) => ({ role, content }));
    const { data } = activeConversation
      ? await api.post<Conversation>(`/ai/conversations/${activeConversation.id}/messages`, { messages: payload })
      : await api.post<Conversation>('/ai/conversations', {
          title: newMessages[0].content.slice(0, 100),
          messages: payload,
        });
    setActiveConversation(data);
    setConversations(prev => [data, ...prev.filter(conv => conv.id !== data.id)]);
    setPendingMessages([]);
  };

  const retrySave = async () => {
    if (busyRef.current) return;
    busyRef.current = true;
    setIsLoading(true);
    try {
      await saveMessages(pendingMessages);
      success('Conversation saved');
    } catch (err) {
      console.error('Failed to save AI history:', err);
      error('Failed to save conversation. Please retry.');
    } finally {
      busyRef.current = false;
      setIsLoading(false);
    }
  };

  const selectConversation = async (id: string) => {
    if (busyRef.current || pendingMessages.length > 0) return;
    setRevealingMessage(null);
    followBottomRef.current = true;
    if (!id) {
      setActiveConversation(null);
      setMessages([]);
      return;
    }
    busyRef.current = true;
    setIsLoading(true);
    try {
      const { data } = await api.get<Conversation>(`/ai/conversations/${encodeURIComponent(id)}`);
      setActiveConversation(data);
      setMessages(data.messages);
    } catch (err) {
      console.error('Failed to retrieve AI conversation:', err);
      error('Failed to load conversation');
    } finally {
      busyRef.current = false;
      setIsLoading(false);
    }
  };

  const handleAsk = async () => {
    if (busyRef.current || historyStatus !== 'ready' || pendingMessages.length > 0) return;
    if (!question.trim()) {
      error('Please enter a question');
      return;
    }

    busyRef.current = true;
    setIsLoading(true);
    setIsAsking(true);
    const currentQuestion = question;
    const userMessage: ChatMessage = { role: 'USER', content: currentQuestion, createdAt: new Date().toISOString() };
    followBottomRef.current = true;
    setRevealingMessage(null);
    setMessages(previous => [...previous, userMessage]);
    setQuestion('');

    try {
      const response = await api.post('/ai/ask', { question: currentQuestion });
      const assistantMessage: ChatMessage = { role: 'ASSISTANT', content: response.data.answer, createdAt: new Date().toISOString() };
      const newMessages = [userMessage, assistantMessage];
      setIsAsking(false);
      setMessages(previous => [...previous, assistantMessage]);
      setRevealingMessage(openRef.current ? assistantMessage : null);
      setPendingMessages(newMessages);
      success('Got response from AI assistant!');
      try {
        await saveMessages(newMessages);
      } catch (err) {
        console.error('Failed to save AI history:', err);
        error('AI response received, but history could not be saved. Please retry saving.');
      }
    } catch (err) {
      console.error('AI error:', err);
      error('Failed to get AI response');
      setMessages(previous => previous.filter(message => message !== userMessage));
      setQuestion(currentQuestion);
    } finally {
      busyRef.current = false;
      setIsAsking(false);
      setIsLoading(false);
    }
  };

  const deleteHistory = async (currentOnly = false) => {
    if (busyRef.current) return;
    busyRef.current = true;
    setIsLoading(true);
    try {
      await api.delete(currentOnly && activeConversation
        ? `/ai/conversations/${activeConversation.id}`
        : '/ai/conversations');
      setConversations(prev => currentOnly ? prev.filter(conv => conv.id !== activeConversation?.id) : []);
      setActiveConversation(null);
      setRevealingMessage(null);
      followBottomRef.current = true;
      setMessages([]);
      setPendingMessages([]);
      success(currentOnly ? 'Conversation deleted' : 'Conversation history cleared');
    } catch (err) {
      console.error('Failed to delete AI history:', err);
      error('Failed to delete conversation history');
    } finally {
      busyRef.current = false;
      setIsLoading(false);
    }
  };

  return (
    <>
      <button
        aria-label="Open AI Assistant"
        onClick={() => {
          followBottomRef.current = true;
          setIsOpen(true);
          if (historyStatus === 'idle' || historyStatus === 'error') void loadHistory();
        }}
        className="fixed bottom-6 right-6 z-40 p-4 bg-primary-600 text-white rounded-full shadow-lg hover:bg-primary-700 transition-all duration-200"
      >
        <Bot className="h-6 w-6" />
      </button>

      <Modal
        isOpen={isOpen}
        onClose={() => { setIsOpen(false); setRevealingMessage(null); }}
        title="AI Assistant"
        size="lg"
      >
        <div className="space-y-4 h-[min(600px,calc(var(--app-viewport-height)-9rem))] min-h-[420px] flex flex-col">
          <div className="bg-blue-50 dark:bg-blue-900/20 p-4 rounded-lg flex-shrink-0">
            <p className="text-sm text-blue-700 dark:text-blue-300">
              🤖 Ask me anything about your tasks, projects, or team. I can help you find information, suggest priorities, and more!
            </p>
          </div>

          <div className="flex items-center gap-2">
            <select
              aria-label="Conversation history"
              value={activeConversation?.id ?? ''}
              disabled={isLoading || historyStatus !== 'ready' || pendingMessages.length > 0}
              onChange={e => void selectConversation(e.target.value)}
              className="min-w-0 flex-1 rounded-lg border border-gray-300 p-2 text-sm dark:border-gray-700 dark:bg-gray-800 dark:text-white"
            >
              <option value="">New conversation</option>
              {conversations.map(conv => <option key={conv.id} value={conv.id}>{conv.title}</option>)}
            </select>
            <Button variant="ghost" size="sm" disabled={isLoading || historyStatus !== 'ready' || pendingMessages.length > 0} onClick={() => void selectConversation('')}>
              New chat
            </Button>
            {activeConversation && (
              <Button variant="ghost" size="sm" disabled={isLoading || pendingMessages.length > 0} onClick={() => void deleteHistory(true)}>
                Delete
              </Button>
            )}
          </div>
          {historyStatus === 'loading' && <p role="status" className="text-sm text-gray-500">Loading history...</p>}
          {historyStatus === 'error' && (
            <Button variant="ghost" size="sm" onClick={() => void loadHistory()}>Retry loading history</Button>
          )}
          {pendingMessages.length > 0 && !isLoading && (
            <div role="alert" className="flex items-center gap-2 text-sm text-red-600 dark:text-red-400">
              <span>These messages have not been saved.</span>
              <Button variant="ghost" size="sm" onClick={() => void retrySave()}>Retry save</Button>
            </div>
          )}
          <div ref={chatRef} role="log" aria-label="AI conversation" tabIndex={0}
            onScroll={event => {
              const panel = event.currentTarget;
              followBottomRef.current = panel.scrollHeight - panel.clientHeight - panel.scrollTop <= 64;
            }}
            style={{ overflowAnchor: 'none' }}
            className="flex-1 overflow-y-auto overscroll-contain space-y-4 min-h-0">
            {messages.length === 0 ? (
              <div className="text-center py-8 text-gray-500 dark:text-gray-400">
                <Bot className="h-12 w-12 mx-auto mb-2 opacity-50" />
                <p>No conversations yet. Ask me something!</p>
              </div>
            ) : (
              messages.map((message, index) => (
                <div key={index} role="article" aria-label={message.role === 'USER' ? 'Your message' : 'Assistant message'}
                  aria-busy={message === revealingMessage && isRevealing}
                  className={message.role === 'USER'
                  ? 'bg-gray-100 dark:bg-gray-800 rounded-lg p-3'
                  : 'bg-blue-50 dark:bg-blue-900/20 rounded-lg p-3 ml-4'}>
                  <div className="flex items-start space-x-2">
                    <div className="flex-shrink-0">
                      {message.role === 'USER' ? (
                        <ProfilePicture avatarOnly />
                      ) : <Bot className="h-5 w-5 text-primary-600" />}
                    </div>
                    <div className="flex-1 min-w-0">
                      <p className="text-xs text-gray-500 dark:text-gray-400">
                        {message.role === 'USER' ? 'You' : 'AI Assistant'}
                        {message.role === 'USER' && (message.createdAt || activeConversation?.createdAt) && (
                          <span className="ml-2">
                            {new Date(message.createdAt ?? activeConversation!.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
                          </span>
                        )}
                      </p>
                      {message.role === 'USER' ? (
                        <p className="text-sm text-gray-900 dark:text-white mt-1 whitespace-pre-wrap break-words">{message.content}</p>
                      ) : (
                        <div className="text-sm text-gray-700 dark:text-gray-300 mt-1 break-words [&_p]:my-2 [&_ul]:list-disc [&_ul]:pl-5 [&_ol]:list-decimal [&_ol]:pl-5 [&_li]:my-1 [&_h1]:text-xl [&_h2]:text-lg [&_h3]:text-base [&_h1]:font-bold [&_h2]:font-bold [&_h3]:font-bold [&_blockquote]:border-l-4 [&_blockquote]:pl-3 [&_pre]:overflow-x-auto [&_pre]:rounded [&_pre]:bg-gray-100 [&_pre]:p-3 dark:[&_pre]:bg-gray-800 [&_code]:font-mono [&_a]:text-primary-600 [&_a]:underline [&_th]:border [&_th]:border-gray-400 [&_th]:p-2 [&_td]:border [&_td]:border-gray-400 [&_td]:p-2 [&_hr]:my-3">
                          <ReactMarkdown remarkPlugins={[remarkGfm]} components={{
                            table: ({ children }) => <div className="overflow-x-auto"><table className="my-2 w-full border-collapse">{children}</table></div>,
                          }}>
                            {message === revealingMessage ? visibleAnswer : message.content}
                          </ReactMarkdown>
                        </div>
                      )}
                    </div>
                  </div>
                </div>
              ))
            )}
            {isAsking && (
              <div role="status" aria-label="AI assistant is thinking" className="bg-blue-50 dark:bg-blue-900/20 rounded-lg p-3 ml-4">
                <div className="flex items-start space-x-2">
                  <Bot className="h-5 w-5 text-primary-600 animate-pulse" />
                  <div className="flex-1">
                    <p className="text-sm text-gray-600 dark:text-gray-400">Thinking...</p>
                  </div>
                </div>
              </div>
            )}
          </div>

          <div className="space-y-2 flex-shrink-0 border-t border-gray-200 dark:border-gray-700 pt-4">
            <div className="flex space-x-2">
              <textarea
                aria-label="Question for AI assistant"
                value={question}
                onChange={(e) => setQuestion(e.target.value)}
                placeholder="Ask a question..."
                rows={2}
                className="min-w-0 flex-1 px-3 py-2 border border-gray-300 dark:border-gray-700 rounded-lg focus:outline-none focus:ring-2 focus:ring-primary-500 focus:border-transparent dark:bg-gray-800 dark:text-white resize-none"
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && !e.shiftKey) {
                    e.preventDefault();
                    handleAsk();
                  }
                }}
              />
              <Button
                aria-label="Send question"
                onClick={handleAsk}
                disabled={isLoading || historyStatus !== 'ready' || pendingMessages.length > 0 || !question.trim()}
                className="self-end"
              >
                {isLoading ? (
                  <Loader2 className="h-4 w-4 animate-spin" />
                ) : (
                  <Send className="h-4 w-4" />
                )}
              </Button>
            </div>
            {(conversations.length > 0 || messages.length > 0) && (
              <Button
                variant="ghost"
                size="sm"
                onClick={() => void deleteHistory()}
                disabled={isLoading || historyStatus !== 'ready'}
                className="text-xs text-gray-500 hover:text-red-500"
              >
                Clear History
              </Button>
            )}
          </div>
        </div>
      </Modal>
    </>
  );
};

export default AIAssistant;
