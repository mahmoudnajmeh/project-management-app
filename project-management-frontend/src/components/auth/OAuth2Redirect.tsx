import { getReturnPage } from '../../utils/navigation';
import { hasTeamInvitation } from '../../utils/teamInvitation';
import React, { useEffect, useRef, useState } from 'react';
import { useAuth } from '../../hooks/useAuth';

const OAuth2Redirect: React.FC = () => {
  const { handleOAuthRedirect } = useAuth();
  const started = useRef(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (started.current) return;
    started.current = true;

    const completeLogin = async () => {
      try {
        const success = await handleOAuthRedirect();
        if (!success) {
          setError('Authentication failed: missing token or username.');
          return;
        }
        // A full navigation lets the existing AuthProvider read the saved token.
        window.location.replace(hasTeamInvitation() ? '/team' : getReturnPage());
      } catch (err) {
        console.error('OAuth2 redirect failed:', err);
        setError('Could not complete authentication. Please try again.');
      }
    };

    void completeLogin();
  }, [handleOAuthRedirect]);

  return (
    <div className="min-h-screen flex items-center justify-center bg-gray-900 text-white">
      <div className="text-center">
        {error ? (
          <>
            <p role="alert" className="mb-4">{error}</p>
            <a href="/login" className="text-blue-400 underline">Return to login</a>
          </>
        ) : (
          <p>Completing sign in...</p>
        )}
      </div>
    </div>
  );
};

export default OAuth2Redirect;
