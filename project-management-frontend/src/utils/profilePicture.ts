interface ProfilePictureFields {
  profilePictureFileName?: string | null;
  profilePictureUrl?: string | null;
  profilePicturePath?: string | null;
}

export function getProfilePictureUrl(user?: ProfilePictureFields | null): string | null {
  if (!user) return null;
  const apiBaseUrl = (import.meta.env.VITE_API_URL || 'http://localhost:8080/api').replace(/\/+$/, '');

  if (user.profilePictureFileName) {
    return `${apiBaseUrl}/users/profile-picture/${user.profilePictureFileName}?t=${Date.now()}`;
  }

  const pictureUrl = user.profilePictureUrl || user.profilePicturePath;
  if (!pictureUrl) return null;
  if (/^(https?:)?\/\//i.test(pictureUrl)) return pictureUrl;

  const backendBaseUrl = apiBaseUrl.replace(/\/api$/, '');
  return `${backendBaseUrl}/${pictureUrl.replace(/^\/+/, '')}`;
}
