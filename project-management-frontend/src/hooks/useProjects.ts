import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { projectsApi } from '../api/projects';
import type { Project, ProjectCreateRequest, ProjectUpdateRequest } from '../types/project';
import { useToast } from './useToast';
import { getApiError } from '../utils/apiError';

export const useProjects = () => {
  const queryClient = useQueryClient();
  const toast = useToast();

  const projectsQuery = useQuery({
    queryKey: ['projects'],
    queryFn: async () => {
      try {
        const response = await projectsApi.getAll();
        return response.data || [];
      } catch (error) {
        console.error('Error fetching projects:', error);
        return [];
      }
    },
  });

  const myProjectsQuery = useQuery({
    queryKey: ['my-projects'],
    queryFn: async () => {
      try {
        const response = await projectsApi.getMyProjects();
        return response.data || [];
      } catch (error) {
        console.error('Error fetching my projects:', error);
        return [];
      }
    },
  });

  const createProjectMutation = useMutation({
    mutationFn: (data: ProjectCreateRequest) => 
      projectsApi.create(data).then(res => res.data),
    onSuccess: (newProject) => {
      queryClient.invalidateQueries({ queryKey: ['reports'] });
      queryClient.setQueryData(['projects'], (old: Project[] = []) => [...old, newProject]);
      queryClient.setQueryData(['my-projects'], (old: Project[] = []) => [...old, newProject]);
      toast.success('Project created successfully!');
    },
    onError: (error: any) => {
      toast.error(getApiError(error, 'Failed to create project'));
    },
  });

  const updateProjectMutation = useMutation({
    mutationFn: async ({ id, data }: { id: number; data: ProjectUpdateRequest }) => {
      const { teamId, ...details } = data;
      const response = await projectsApi.update(id, details);
      if (teamId === undefined) return response.data;
      const teamResponse = teamId === null
        ? await projectsApi.detachTeam(id)
        : await projectsApi.associateTeam(id, teamId);
      return teamResponse.data;
    },
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: ['projects'] });
      queryClient.invalidateQueries({ queryKey: ['my-projects'] });
      queryClient.invalidateQueries({ queryKey: ['project-members'] });
      queryClient.invalidateQueries({ queryKey: ['project-assignees'] });
    },
    onSuccess: (updatedProject) => {
      queryClient.invalidateQueries({ queryKey: ['reports'] });
      queryClient.setQueryData(['projects'], (old: Project[] = []) =>
        old.map(project => project.id === updatedProject.id ? updatedProject : project)
      );
      queryClient.setQueryData(['my-projects'], (old: Project[] = []) =>
        old.map(project => project.id === updatedProject.id ? updatedProject : project)
      );
      toast.success('Project updated successfully!');
    },
    onError: (error: any) => {
      toast.error(getApiError(error, 'Failed to update project'));
    },
  });

  const deleteProjectMutation = useMutation({
    mutationFn: (id: number) => projectsApi.delete(id),
    onSuccess: (_, id) => {
      queryClient.invalidateQueries({ queryKey: ['reports'] });
      queryClient.setQueryData(['projects'], (old: Project[] = []) =>
        old.filter(project => project.id !== id)
      );
      queryClient.setQueryData(['my-projects'], (old: Project[] = []) =>
        old.filter(project => project.id !== id)
      );
      toast.success('Project deleted successfully!');
    },
    onError: (error: any) => {
      toast.error(error.response?.data?.error || 'Failed to delete project');
    },
  });

  return {
    projects: projectsQuery.data || [],
    myProjects: myProjectsQuery.data || [],
    isLoading: projectsQuery.isLoading || myProjectsQuery.isLoading,
    error: projectsQuery.error || myProjectsQuery.error,
    createProject: createProjectMutation.mutate,
    createProjectAsync: createProjectMutation.mutateAsync,
    updateProject: updateProjectMutation.mutate,
    updateProjectAsync: updateProjectMutation.mutateAsync,
    deleteProject: deleteProjectMutation.mutate,
    deleteProjectAsync: deleteProjectMutation.mutateAsync,
    isCreating: createProjectMutation.isPending,
    isUpdating: updateProjectMutation.isPending,
    isDeleting: deleteProjectMutation.isPending,
  };
};