import React from 'react';
import ReactDOM from 'react-dom/client';
import App from './App';
import './styles/globals.css';
import { captureTeamInvitation } from './utils/teamInvitation';
import { initializeNotificationAudio, disposeNotificationAudio } from './utils/notificationSound';

captureTeamInvitation();
initializeNotificationAudio();

if (import.meta.hot) import.meta.hot.dispose(disposeNotificationAudio);

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>
);
