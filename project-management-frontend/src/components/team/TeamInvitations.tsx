import React, { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useSearchParams } from 'react-router-dom';
import { Users } from 'lucide-react';
import { teamsApi, type TeamInvitation } from '../../api/teams';
import { useAuth } from '../../hooks/useAuth';
import { useToast } from '../../hooks/useToast';
import { getApiError } from '../../utils/apiError';
import { captureTeamInvitation, clearTeamInvitation, getTeamInvitationLinkError, getTeamInvitationToken } from '../../utils/teamInvitation';
import Button from '../common/Button';
import Card from '../common/Card';
import LoadingSpinner from '../common/LoadingSpinner';

interface TeamInvitationsProps {
  teams: { id: number; name: string }[];
  onAccepted: () => Promise<void>;
}

const TeamInvitations: React.FC<TeamInvitationsProps> = ({ teams, onAccepted }) => {
  const { user } = useAuth();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();
  const [linkError, setLinkError] = useState(getTeamInvitationLinkError);
  const [accepting, setAccepting] = useState<number | null>(null);
  const [feedback, setFeedback] = useState('');
  const [acceptError, setAcceptError] = useState<{ id: number; message: string } | null>(null);
  const submitting = useRef(false);

  useEffect(() => {
    if (!searchParams.has('invitation')) return;
    captureTeamInvitation();
    setLinkError(getTeamInvitationLinkError());
    setSearchParams(previous => {
      const next = new URLSearchParams(previous);
      next.delete('invitation');
      return next;
    }, { replace: true });
  }, [searchParams, setSearchParams]);

  const invitations = useQuery({
    queryKey: ['team-invitations', user?.id],
    enabled: !!user,
    queryFn: async () => {
      const response = await teamsApi.getInvitations();
      return Promise.all(response.data.map(async invitation => {
        if (invitation.teamName) return invitation;
        const knownTeam = teams.find(team => team.id === invitation.teamId);
        if (knownTeam) return { ...invitation, teamName: knownTeam.name };
        try {
          const teamResponse = await teamsApi.getTeam(invitation.teamId);
          return { ...invitation, teamName: teamResponse.data.name as string };
        } catch {
          return invitation;
        }
      }));
    },
  });

  const acceptInvitation = async (invitation: TeamInvitation) => {
    if (!user || submitting.current) return;
    const token = getTeamInvitationToken(invitation.teamId, user.email);
    if (!token) {
      setAcceptError({ id: invitation.id, message: 'Open the invitation email to accept this invitation.' });
      return;
    }
    submitting.current = true;
    setAccepting(invitation.id);
    setAcceptError(null);
    setFeedback('');
    try {
      const response = await teamsApi.acceptInvitation(invitation.teamId, token);
      clearTeamInvitation(invitation.teamId, user.email);
      queryClient.setQueryData<TeamInvitation[]>(['team-invitations', user.id], previous => previous?.filter(item => item.id !== invitation.id));
      const name = response.data.name || invitation.teamName;
      const message = name ? `You joined ${name}.` : 'Team invitation accepted!';
      setFeedback(message);
      setLinkError('');
      toast.success(message);
      const refreshed = await Promise.allSettled([
        onAccepted(),
        ...['team-invitations', 'my-teams', 'projects', 'my-projects', 'project-members', 'project-assignees'].map(key =>
          queryClient.invalidateQueries({ queryKey: [key] })
        ),
      ]);
      if (refreshed.some(result => result.status === 'rejected')) {
        setFeedback(`${message} Some membership details could not refresh. Reload the page to try again.`);
      }
    } catch (error: any) {
      setAcceptError({ id: invitation.id, message: getApiError(error, 'Could not accept this invitation. Please try again.') });
      if ([409, 410].includes(error.response?.status)) {
        clearTeamInvitation(invitation.teamId, user.email);
      }
    } finally {
      submitting.current = false;
      setAccepting(null);
    }
  };

  return (
    <Card>
      <div className="p-6 space-y-4">
        <h2 className="text-lg font-semibold text-gray-900 dark:text-white">Pending Invitations</h2>
        {feedback && <p role="status" className="text-sm text-green-700 dark:text-green-300">{feedback}</p>}
        {linkError && <p role="alert" className="text-sm text-red-600 dark:text-red-400">{linkError}</p>}
        {invitations.isLoading ? <LoadingSpinner /> : invitations.isError ? (
          <div role="alert" className="text-sm text-red-600 dark:text-red-400">
            <p>{getApiError(invitations.error, 'Failed to load pending invitations')}</p>
            <Button variant="ghost" onClick={() => void invitations.refetch()}>Retry</Button>
          </div>
        ) : !invitations.data?.length ? (
          <p className="text-sm text-gray-600 dark:text-gray-400">No pending invitations. If you expected an invitation, check that you are signed in with the invited email address.</p>
        ) : invitations.data.map(invitation => {
          const canAccept = !!user && !!getTeamInvitationToken(invitation.teamId, user.email);
          return (
            <div key={invitation.id} className="space-y-4 border border-gray-200 dark:border-gray-700 rounded-lg p-4">
              <div className="flex items-start gap-3">
                <div className="shrink-0 rounded-lg bg-primary-100 dark:bg-primary-900 p-3">
                  <Users className="h-5 w-5 text-primary-600 dark:text-primary-400" />
                </div>
                <div className="min-w-0">
                  <h3 className="font-semibold text-gray-900 dark:text-white break-words">{invitation.teamName || 'Team invitation'}</h3>
                  <p className="text-sm text-gray-600 dark:text-gray-400">You’re invited to join {invitation.teamName || 'a team'} and collaborate on its projects.</p>
                  <p className="mt-1 text-xs text-gray-500 dark:text-gray-400">Expires {new Date(invitation.expiresAt).toLocaleDateString()}</p>
                </div>
              </div>
              {acceptError?.id === invitation.id && <p role="alert" className="text-sm text-red-600 dark:text-red-400">{acceptError.message}</p>}
              {!canAccept && <p className="text-sm text-gray-600 dark:text-gray-400">Open the invitation email to accept this invitation.</p>}
              <Button className="w-full sm:w-auto" onClick={() => void acceptInvitation(invitation)}
                isLoading={accepting === invitation.id} disabled={accepting !== null || !canAccept}>
                Accept Invitation
              </Button>
            </div>
          );
        })}
      </div>
    </Card>
  );
};

export default TeamInvitations;
