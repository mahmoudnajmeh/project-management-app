import React, { useState, useEffect } from 'react';

interface TeamPhotoProps {
  teamId: number;
  photoReference?: string | null;
  alt: string;
  className?: string;
}

const TeamPhoto: React.FC<TeamPhotoProps> = ({ teamId, photoReference, alt, className }) => {
  const [image, setImage] = useState<{ source: string; url: string } | null>(null);
  const source = photoReference ? `${teamId}:${photoReference}` : null;

  useEffect(() => {
    if (!source) return;
    const token = localStorage.getItem('token');
    if (!token) return;
    const controller = new AbortController();
    let objectUrl: string | undefined;

    const fetchTeamPhoto = async () => {
      try {
        const response = await fetch(`/api/teams/${teamId}/photo`, {
          headers: { Authorization: `Bearer ${token}` },
          signal: controller.signal,
        });
        if (!response.ok) return;
        const blob = await response.blob();
        if (controller.signal.aborted) return;
        objectUrl = URL.createObjectURL(blob);
        setImage({ source, url: objectUrl });
      } catch (error) {
        if (!controller.signal.aborted) console.error('Error loading team photo:', error);
      }
    };

    void fetchTeamPhoto();
    return () => {
      controller.abort();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [teamId, source]);

  if (!source || image?.source !== source) {
    return (
      <div className={`${className} bg-gradient-to-br from-primary-500 to-primary-700 flex items-center justify-center`}>
        <span className="text-white">Team</span>
      </div>
    );
  }

  return <img src={image.url} alt={alt} className={className} onError={() => setImage(null)} />;
};

export default TeamPhoto;
