export interface TeamMember {
  id: number;
  username: string;
  email: string;
  firstName: string;
  lastName: string;
  role: string;
  profilePictureFileName?: string;
  profilePictureUrl?: string;
  profilePicturePath?: string;
  profilePictureContentType?: string;
  lastActivity: string;
  createdAt: string;
  updatedAt: string;
}

export interface Team {
  id: number;
  name: string;
  description: string;
  createdBy: TeamMember;
  members: TeamMember[];
  createdAt: string;
  teamPhotoFileName?: string;
  teamPhotoUrl?: string;
  teamPhotoPath?: string;
}

export const getTeamMembers = (teams: Team[], currentUser: TeamMember | null): TeamMember[] => {
  const visibleUsers = new Map<number, TeamMember>();
  if (currentUser) {
    visibleUsers.set(currentUser.id, currentUser);
  }
  for (const team of teams) {
    if (team.createdBy) {
      visibleUsers.set(team.createdBy.id, team.createdBy);
    }
    for (const member of team.members || []) {
      visibleUsers.set(member.id, member);
    }
  }
  return Array.from(visibleUsers.values())
    .map(user => ({
      ...user,
      profilePictureFileName: user.profilePictureFileName ?? undefined,
      lastActivity: user.lastActivity || user.updatedAt,
    }))
    .sort((a, b) => {
      if (currentUser && a.id === currentUser.id) return -1;
      if (currentUser && b.id === currentUser.id) return 1;
      return new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime();
    });
};
