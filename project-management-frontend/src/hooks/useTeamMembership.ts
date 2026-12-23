import { useQuery } from '@tanstack/react-query';
import { teamsApi } from '../api/teams';
import type { AuthUser } from '../types/auth';
import { getTeamMembers, type Team, type TeamMember } from '../utils/teamMembers';

export const useTeamMembership = (user: AuthUser | null) => {
  const query = useQuery({
    queryKey: ['my-teams', user?.id],
    enabled: !!user,
    staleTime: 0,
    queryFn: async (): Promise<Team[]> => (await teamsApi.getMyTeams()).data,
  });
  const teams = query.data ?? [];
  return {
    ...query,
    teams,
    members: getTeamMembers(teams, user as TeamMember | null),
  };
};
