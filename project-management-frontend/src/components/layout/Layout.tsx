import React, { useEffect } from 'react';
import { Outlet, useLocation } from 'react-router-dom';
import { usePersistentState } from '../../hooks/usePersistentState';
import { writeUiPreference } from '../../utils/uiPreferences';
import { isAppPage } from '../../utils/navigation';
import Header from './Header';
import Sidebar from './Sidebar';
import AIAssistant from '../ai/AIAssistant';

const Layout: React.FC = () => {
  const [sidebarOpen, setSidebarOpen] = usePersistentState('layout.sidebarOpen', false);
  const location = useLocation();

  useEffect(() => {
    const page = location.pathname + location.search + location.hash;
    if (isAppPage(page)) writeUiPreference('navigation.lastPage', page);
  }, [location.pathname, location.search, location.hash]);

  useEffect(() => {
    console.log('Layout mounted, AI Assistant should be visible');
  }, []);

  return (
    <div className="min-h-[var(--app-viewport-height)] min-w-0 bg-gray-50 dark:bg-gray-900">
      <Header onMenuClick={() => setSidebarOpen(previous => !previous)} />
      <div className="flex">
        <Sidebar
          isOpen={sidebarOpen}
          onClose={() => setSidebarOpen(false)}
        />
        <main className="min-w-0 flex-1 p-3 sm:p-4 lg:p-6">
          <div className="mx-auto w-full min-w-0 max-w-7xl">
            <Outlet />
          </div>
        </main>
      </div>
      <AIAssistant />
    </div>
  );
};

export default Layout;