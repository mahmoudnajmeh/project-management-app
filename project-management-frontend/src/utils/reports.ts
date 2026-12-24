import type { Project } from '../types/project';
import type { Task } from '../types/task';

export function summarizeReport(projects: Project[], tasks: Task[], now = new Date()) {
  const projectIds = new Set(projects.map(project => project.id));
  const scopedTasks = [...new Map(tasks.filter(task => projectIds.has(task.project?.id)).map(task => [task.id, task])).values()];
  const projectStatuses = { PLANNED: 0, IN_PROGRESS: 0, COMPLETED: 0, CANCELLED: 0 };
  const taskStatuses = { TODO: 0, IN_PROGRESS: 0, REVIEW: 0, DONE: 0 };
  const priorities = { URGENT: 0, HIGH: 0, MEDIUM: 0, LOW: 0 };
  for (const project of projects) projectStatuses[project.status]++;
  for (const task of scopedTasks) {
    taskStatuses[task.status]++;
    priorities[task.priority]++;
  }
  const overdueTasks = scopedTasks.filter(task => task.status !== 'DONE' && task.dueDate
    && new Date(task.dueDate).getTime() < now.getTime()).length;
  const progress = projects.map(project => {
    const projectTasks = scopedTasks.filter(task => task.project.id === project.id);
    const done = projectTasks.filter(task => task.status === 'DONE').length;
    return { project, total: projectTasks.length, done, percent: projectTasks.length ? Math.round(done / projectTasks.length * 100) : 0 };
  });
  return {
    projects, tasks: scopedTasks, projectStatuses, taskStatuses, priorities, overdueTasks, progress,
    totalProjects: projects.length,
    totalTasks: scopedTasks.length,
    taskCompletionRate: scopedTasks.length ? Math.round(taskStatuses.DONE / scopedTasks.length * 100) : 0,
    projectCompletionRate: projects.length ? Math.round(projectStatuses.COMPLETED / projects.length * 100) : 0,
  };
}

export const statusLabel = (value: string) => value.toLowerCase().replaceAll('_', ' ').replace(/^./, letter => letter.toUpperCase());

export function reportToCSV(report: ReturnType<typeof summarizeReport>, scope: string, generatedAt = new Date()) {
  const rows: unknown[][] = [
    ['Report generated', generatedAt.toISOString()], ['Project scope', scope], ['Period', 'Current status, all dates'], [],
    ['Metric', 'Value'], ['Total projects', report.totalProjects], ['Completed projects', report.projectStatuses.COMPLETED],
    ['Projects completed', `${report.projectCompletionRate}%`], ['Total tasks', report.totalTasks],
    ['Task completion', `${report.taskCompletionRate}%`], ['Overdue tasks', report.overdueTasks], [],
    ['Task status', 'Count'], ...Object.entries(report.taskStatuses).map(([status, count]) => [statusLabel(status), count]), [],
    ['Project status', 'Count'], ...Object.entries(report.projectStatuses).map(([status, count]) => [statusLabel(status), count]), [],
    ['Task priority', 'Count'], ...Object.entries(report.priorities).map(([priority, count]) => [statusLabel(priority), count]), [],
    ['Projects'], ['Name', 'Status', 'Tasks', 'Done', 'Task progress'],
    ...report.progress.map(({ project, total, done, percent }) => [project.name, statusLabel(project.status), total, done, `${percent}%`]), [],
    ['Tasks'], ['Title', 'Status', 'Priority', 'Due date', 'Assigned to', 'Project'],
    ...report.tasks.map(task => [task.title, statusLabel(task.status), statusLabel(task.priority), task.dueDate || '',
      task.assignedUser ? `${task.assignedUser.firstName} ${task.assignedUser.lastName}` : 'Unassigned', task.project.name]),
  ];
  return rows.map(row => row.map(value => `"${String(value ?? '').replaceAll('"', '""')}"`).join(',')).join('\r\n');
}
