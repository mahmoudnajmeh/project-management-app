import api from '.';
import type { AxiosRequestConfig } from 'axios';
import type { Project, ProjectCreateRequest, ProjectUpdateRequest } from '../types/project';

export const projectsApi = {
  getMembers: (projectId: number) =>
    api.get<Project['createdBy'][]>(`/projects/${projectId}/members`),

  associateTeam: (projectId: number, teamId: number) =>
    api.put<Project>(`/projects/${projectId}/team/${teamId}`),

  detachTeam: (projectId: number) =>
    api.delete<Project>(`/projects/${projectId}/team`),

  getById: (id: number) => 
    api.get<Project>(`/projects/${id}`),
    
  getAll: () => 
    api.get<Project[]>('/projects'),
    
  getMyProjects: (config?: AxiosRequestConfig) =>
    api.get<Project[]>('/projects/my-projects', config),
    
  create: (data: ProjectCreateRequest) => 
    api.post<Project>('/projects', data),
    
  update: (id: number, data: ProjectUpdateRequest) => 
    api.put<Project>(`/projects/${id}`, data),
    
  delete: (id: number) => 
    api.delete(`/projects/${id}`),
    
  search: (name: string) => 
    api.get<Project[]>(`/projects/search?name=${name}`),
};
