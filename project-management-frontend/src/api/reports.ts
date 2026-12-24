import { projectsApi } from './projects';
import { tasksApi } from './tasks';
import type { Task } from '../types/task';

export const reportsApi = {
  getCurrent: async ({ signal }: { signal?: AbortSignal } = {}) => {
    const deadline = AbortSignal.timeout(15000);
    const config = { signal: signal ? AbortSignal.any([signal, deadline]) : deadline, timeout: 15000 };
    const response = await projectsApi.getMyProjects(config);
    if (!Array.isArray(response.data)) throw new Error('Invalid projects response');
    const projects = [...new Map(response.data.map(project => [project.id, project])).values()];
    const groups = await Promise.all(projects.map(async project => {
      const { data } = await tasksApi.getByProject(project.id, config);
      if (!Array.isArray(data)) throw new Error('Invalid tasks response');
      return (data as Task[]).map(task => ({ ...task, project: { id: project.id, name: project.name } }));
    }));
    const tasks = [...new Map(groups.flat().map(task => [task.id, task])).values()];
    return { projects, tasks };
  },
};
