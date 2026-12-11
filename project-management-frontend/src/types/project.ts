import type { Task } from './task';

export type ProjectStatus = 'PLANNED' | 'IN_PROGRESS' | 'COMPLETED' | 'CANCELLED';

export interface Project {
  team?: { id: number; name: string } | null;
  teamId?: number | null;
  id: number;
  name: string;
  description: string;
  status: ProjectStatus;
  startDate: string;
  endDate: string;
  createdAt: string;
  updatedAt: string;
  createdBy: {
    id: number;
    username: string;
    firstName: string;
    lastName: string;
  };
  tasks: Task[];
}

export interface ProjectCreateRequest {
  teamId?: number;
  name: string;
  description: string;
  startDate?: string;
  endDate?: string;
}

export interface ProjectUpdateRequest {
  teamId?: number | null;
  name?: string;
  description?: string;
  status?: ProjectStatus;
  startDate?: string;
  endDate?: string;
}
