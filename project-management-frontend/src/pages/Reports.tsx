import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Download, PieChart, TrendingUp, CheckSquare, FolderKanban } from 'lucide-react';
import { useAuth } from '../hooks/useAuth';
import { reportsApi } from '../api/reports';
import { reportToCSV, statusLabel, summarizeReport } from '../utils/reports';
import Card, { CardHeader, CardContent } from '../components/common/Card';
import Button from '../components/common/Button';
import LoadingSpinner from '../components/common/LoadingSpinner';
import { useToast } from '../hooks/useToast';

const colors = {
  PLANNED: 'bg-yellow-500', IN_PROGRESS: 'bg-blue-500', COMPLETED: 'bg-green-500', CANCELLED: 'bg-gray-500',
  TODO: 'bg-gray-500', REVIEW: 'bg-purple-500', DONE: 'bg-green-500',
  URGENT: 'bg-red-500', HIGH: 'bg-orange-500', MEDIUM: 'bg-yellow-500', LOW: 'bg-green-500',
};

const Reports = () => {
  const { user, isLoading: authLoading, initialLoad, refreshUser } = useAuth();
  const [selectedProject, setSelectedProject] = useState('all');
  const { success, error } = useToast();
  const query = useQuery({
    queryKey: ['reports', user?.id],
    queryFn: reportsApi.getCurrent,
    enabled: !!user,
    retry: false,
    staleTime: 0,
    refetchOnMount: 'always',
    refetchInterval: 30000,
  });

  if (authLoading || initialLoad || query.isLoading) return <div className="flex justify-center items-center h-64"><LoadingSpinner size="lg" /></div>;
  if (!user || query.isError || !query.data) return (
    <div role="alert" className="space-y-4">
      <h1 className="text-2xl font-bold text-gray-900 dark:text-white">Reports & Analytics</h1>
      <p>Unable to load the report. Try again to see current project and task information.</p>
      <Button onClick={() => user ? query.refetch() : refreshUser()}>Try again</Button>
    </div>
  );

  const allProjects = query.data.projects;
  const activeProject = allProjects.find(project => String(project.id) === selectedProject);
  const projects = activeProject ? [activeProject] : allProjects;
  const scope = activeProject?.name ?? 'All my projects';
  const report = summarizeReport(projects, query.data.tasks);
  const { totalProjects, totalTasks, taskCompletionRate, projectCompletionRate, projectStatuses, taskStatuses, overdueTasks } = report;

  const handleExport = () => {
    try {
      const blob = new Blob(['\uFEFF', reportToCSV(report, scope)], { type: 'text/csv;charset=utf-8;' });
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = `project-report-${new Date().toISOString().split('T')[0]}.csv`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
      success('Report exported as CSV successfully!');
    } catch {
      error('Failed to export report');
    }
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 dark:text-white">Reports & Analytics</h1>
          <p className="text-gray-600 dark:text-gray-400 mt-1">Current status of your projects and their tasks, across all dates.</p>
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <label htmlFor="report-project" className="text-sm text-gray-600 dark:text-gray-400">Project</label>
          <select id="report-project" value={activeProject ? selectedProject : 'all'} onChange={event => setSelectedProject(event.target.value)}
            className="max-w-full px-3 py-2 border border-gray-300 dark:border-gray-700 rounded-lg bg-white dark:bg-gray-800 text-sm">
            <option value="all">All my projects</option>
            {allProjects.map(project => <option key={project.id} value={project.id}>{project.name}</option>)}
          </select>
          <Button variant="secondary" size="sm" onClick={handleExport} disabled={query.isFetching}>
            <Download className="h-4 w-4 mr-2" />Export
          </Button>
        </div>
      </div>

      {!totalProjects && <p className="text-gray-600 dark:text-gray-400">No projects to report yet.</p>}

      <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-4">
        {[
          { title: 'Total Projects', value: totalProjects, icon: FolderKanban, detail: `${projectStatuses.COMPLETED} completed`, rate: undefined },
          { title: 'Total Tasks', value: totalTasks, icon: CheckSquare, detail: `${taskStatuses.DONE} done · ${overdueTasks} overdue`, rate: undefined },
          { title: 'Projects Completed', value: `${projectCompletionRate}%`, icon: TrendingUp, detail: `${projectStatuses.COMPLETED} of ${totalProjects} projects marked completed`, rate: projectCompletionRate },
          { title: 'Task Completion', value: `${taskCompletionRate}%`, icon: PieChart, detail: `${taskStatuses.DONE} of ${totalTasks} tasks done`, rate: taskCompletionRate },
        ].map(({ title, value, icon: Icon, detail, rate }) => (
          <Card key={title}>
            <div className="p-6">
              <div className="flex items-center justify-between mb-4">
                <Icon className="h-6 w-6 text-blue-600 dark:text-blue-400" />
                <span className="text-2xl font-bold text-gray-900 dark:text-white">{value}</span>
              </div>
              <h2 className="text-sm font-medium text-gray-600 dark:text-gray-400">{title}</h2>
              <p className="mt-2 text-sm text-gray-500 dark:text-gray-400">{detail}</p>
              {rate !== undefined && <div className="mt-2 w-full h-2 bg-gray-200 dark:bg-gray-700 rounded-full overflow-hidden">
                <div className="h-full bg-blue-500 rounded-full" style={{ width: `${rate}%` }} />
              </div>}
            </div>
          </Card>
        ))}
      </div>

      <Card>
        <CardHeader title="Project Task Progress" subtitle="Tasks marked done in each project. Project status is tracked separately." />
        <CardContent>
          <div className="space-y-5">
            {report.progress.map(({ project, total, done, percent }) => (
              <div key={project.id}>
                <div className="flex flex-wrap justify-between gap-2 text-sm mb-1">
                  <span className="font-medium text-gray-900 dark:text-white">{project.name}</span>
                  <span>{done} of {total} tasks done · {percent}% · {statusLabel(project.status)}</span>
                </div>
                <div className="w-full h-2 bg-gray-200 dark:bg-gray-700 rounded-full overflow-hidden">
                  <div className="h-full bg-blue-500 rounded-full" style={{ width: `${percent}%` }} />
                </div>
              </div>
            ))}
          </div>
        </CardContent>
      </Card>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        {[
          { title: 'Project Status', counts: projectStatuses, total: totalProjects },
          { title: 'Task Priority', counts: report.priorities, total: totalTasks },
        ].map(({ title, counts, total }) => (
          <Card key={title}>
            <CardHeader title={title} />
            <CardContent>
              <div className="space-y-4">
                {Object.entries(counts).map(([status, count]) => (
                  <div key={status}>
                    <div className="flex justify-between text-sm mb-1"><span>{statusLabel(status)}</span><span>{count}</span></div>
                    <div className="w-full h-2 bg-gray-200 dark:bg-gray-700 rounded-full overflow-hidden">
                      <div className={`h-full rounded-full ${colors[status as keyof typeof colors]}`} style={{ width: `${total ? count / total * 100 : 0}%` }} />
                    </div>
                  </div>
                ))}
              </div>
            </CardContent>
          </Card>
        ))}
      </div>

      <Card>
        <CardHeader title="Task Status" subtitle="Each task has one status. Overdue tasks are counted separately below." />
        <CardContent>
          <div className="grid grid-cols-2 xl:grid-cols-4 gap-4">
            {Object.entries(taskStatuses).map(([status, count]) => (
              <div key={status} className="text-center">
                <div className="text-2xl font-bold text-gray-900 dark:text-white">{count}</div>
                <p className="text-sm mt-2">{status === 'DONE' ? 'Done' : statusLabel(status)}</p>
              </div>
            ))}
          </div>
          <p className="mt-5 text-sm">Overdue: {overdueTasks} unfinished tasks past their due date.</p>
        </CardContent>
      </Card>
    </div>
  );
};

export default Reports;
