import React, { useEffect, useMemo, useId } from 'react';
import { useForm, useWatch } from 'react-hook-form';
import { useQuery } from '@tanstack/react-query';
import { useProjects } from '../../hooks/useProjects';
import { zodResolver } from '@hookform/resolvers/zod';
import { z } from 'zod';
import { Calendar, User } from 'lucide-react';
import { useTasks } from '../../hooks/useTasks';
import { useAuth } from '../../hooks/useAuth';
import Input from '../common/Input';
import Button from '../common/Button';
import type { Priority, Task, TaskCreateRequest, TaskUpdateRequest } from '../../types/task';
import api from '../../api';

const taskSchema = z.object({
  title: z.string().min(1, 'Title is required'),
  description: z.string().min(1, 'Description is required'),
  projectId: z.string().regex(/^[1-9]\d*$/, 'Select a project'),
  assignedUserId: z.string().regex(/^[1-9]\d*$/, 'Select an assignee'),
  priority: z.enum(['LOW', 'MEDIUM', 'HIGH', 'URGENT']),
  dueDate: z.string().optional(),
});

type TaskFormData = z.infer<typeof taskSchema>;

interface TaskFormProps {
  task?: Task;
  initialAssigneeId?: number;
  onSuccess?: () => void;
}

interface User {
  id: number;
  username: string;
  email?: string;
  firstName: string;
  lastName: string;
}

const EMPTY_USERS: User[] = [];

const TaskForm: React.FC<TaskFormProps> = ({ task, initialAssigneeId, onSuccess }) => {
  const { createTaskAsync, updateTaskAsync, isCreating, isUpdating } = useTasks();
  const { myProjects, isLoading: isLoadingProjects } = useProjects();
  const { user: currentUser } = useAuth();
  const projectInputId = useId();
  const assigneeInputId = useId();
  const taskProject = task?.project;
  const projects = useMemo(() => {
    const available = (Array.isArray(myProjects) ? myProjects : []).filter(project => task || project.createdBy?.id === currentUser?.id);
    return taskProject && !available.some(project => project.id === taskProject.id)
      ? [...available, taskProject] : available;
  }, [myProjects, taskProject, task, currentUser?.id]);
  
  const {
    register,
    handleSubmit,
    formState: { errors },
    setValue,
    getValues,
    control,
  } = useForm<TaskFormData>({
    resolver: zodResolver(taskSchema),
    defaultValues: task ? {
      title: task.title,
      description: task.description,
      projectId: task.project?.id?.toString() || '',
      assignedUserId: task.assignedUser?.id?.toString() || currentUser?.id?.toString() || '',
      priority: task.priority || 'MEDIUM',
      dueDate: task.dueDate ? new Date(task.dueDate).toISOString().split('T')[0] : '',
    } : {
      title: '',
      description: '',
      projectId: '',
      assignedUserId: initialAssigneeId?.toString() || currentUser?.id?.toString() || '',
      priority: 'MEDIUM',
      dueDate: '',
    },
  });

  const selectedProjectId = useWatch({ control, name: 'projectId' });
  const selectedAssigneeId = useWatch({ control, name: 'assignedUserId' });
  const validProject = Number.isSafeInteger(Number(selectedProjectId)) && Number(selectedProjectId) > 0
    && projects.some(project => project.id.toString() === selectedProjectId);
  const selectedProject = myProjects.find(project => project.id.toString() === selectedProjectId);
  const canAssign = !!currentUser && selectedProject?.createdBy?.id === currentUser.id;
  const assignees = useQuery({
    queryKey: ['project-assignees', selectedProjectId],
    enabled: validProject,
    retry: false,
    queryFn: async ({ signal }) => {
      const response = await api.get<User[]>(`/users/project/${selectedProjectId}/assignees`, { signal });
      return response.data;
    },
  });
  const users = assignees.data ?? EMPTY_USERS;
  const isLoadingUsers = assignees.isFetching;
  const taskAssigneeId = task?.assignedUser?.id?.toString();
  const currentUserId = currentUser?.id?.toString();

  useEffect(() => {
    const selected = getValues('assignedUserId');
    if (!validProject) {
      if (selected) setValue('assignedUserId', '');
      return;
    }
    if (!assignees.isSuccess || isLoadingUsers) return;
    const preferred = [selected, taskAssigneeId, initialAssigneeId?.toString(), currentUserId]
      .find(id => id && users.some(user => user.id.toString() === id)) ?? '';
    if (preferred !== selected) setValue('assignedUserId', preferred);
  }, [validProject, selectedProjectId, assignees.isSuccess, isLoadingUsers, users, taskAssigneeId, initialAssigneeId, currentUserId, getValues, setValue]);

  const onSubmit = async (data: TaskFormData) => {
    if ((!task && !canAssign) || (task && !canAssign && data.assignedUserId !== taskAssigneeId) || !validProject || isLoadingUsers || assignees.isError || !users.some(user => user.id.toString() === data.assignedUserId)) return;
    try {
      const taskData: TaskCreateRequest | TaskUpdateRequest = {
        title: data.title,
        description: data.description,
        projectId: parseInt(data.projectId),
        ...(canAssign ? { assignedUserId: parseInt(data.assignedUserId) } : {}),
        priority: data.priority as Priority,
      };
      
      if (data.dueDate) {
        taskData.dueDate = `${data.dueDate}T23:59:59`;
      }
      
      if (task) {
        await updateTaskAsync({ id: task.id, data: taskData as TaskUpdateRequest });
      } else {
        await createTaskAsync(taskData as TaskCreateRequest);
      }
      onSuccess?.();
    } catch (error) {
      console.error('Failed to save task:', error);
    }
  };

  return (
    <form onSubmit={handleSubmit(onSubmit)} className="space-y-4">
      <Input
        {...register('title')}
        label="Task Title"
        placeholder="Enter task title"
        error={errors.title?.message}
      />
      
      <div>
        <label className="block text-sm font-medium text-gray-700 dark:text-gray-300 mb-1">
          Description
        </label>
        <textarea
          {...register('description')}
          rows={3}
          className="w-full px-3 py-2 border border-gray-300 dark:border-gray-700 rounded-lg focus:outline-none focus:ring-2 focus:ring-primary-500 focus:border-transparent dark:bg-gray-800 dark:text-white transition-colors"
          placeholder="Describe the task..."
        />
        {errors.description && (
          <p className="mt-1 text-sm text-red-600 dark:text-red-400">
            {errors.description.message}
          </p>
        )}
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
        <div>
          <label htmlFor={projectInputId} className="block text-sm font-medium text-gray-700 dark:text-gray-300 mb-1">
            Project
          </label>
          <select
            id={projectInputId}
            {...register('projectId')}
            disabled={isLoadingProjects || !!task}
            className="w-full px-3 py-2 border border-gray-300 dark:border-gray-700 rounded-lg focus:outline-none focus:ring-2 focus:ring-primary-500 dark:bg-gray-800 dark:text-white"
          >
            <option value="">{isLoadingProjects ? 'Loading projects...' : 'Select a project...'}</option>
            {projects.map(project => <option key={project.id} value={project.id}>{project.name}</option>)}
          </select>
          {errors.projectId && <p className="mt-1 text-sm text-red-600 dark:text-red-400">{errors.projectId.message}</p>}
          {!isLoadingProjects && projects.length === 0 && (
            <p className="mt-1 text-sm text-gray-500 dark:text-gray-400">Create a project before adding a task. Only project owners can assign tasks.</p>
          )}
        </div>
        <div>
          <label className="block text-sm font-medium text-gray-700 dark:text-gray-300 mb-1">
            Priority
          </label>
          <select
            {...register('priority')}
            className="w-full px-3 py-2 border border-gray-300 dark:border-gray-700 rounded-lg focus:outline-none focus:ring-2 focus:ring-primary-500 focus:border-transparent dark:bg-gray-800 dark:text-white"
          >
            <option value="LOW">Low</option>
            <option value="MEDIUM">Medium</option>
            <option value="HIGH">High</option>
            <option value="URGENT">Urgent</option>
          </select>
          {errors.priority && (
            <p className="mt-1 text-sm text-red-600 dark:text-red-400">
              {errors.priority.message}
            </p>
          )}
        </div>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
        <div>
          <label htmlFor={assigneeInputId} className="block text-sm font-medium text-gray-700 dark:text-gray-300 mb-1">
            Assign To
          </label>
          <div className="relative">
            <div className="absolute left-3 top-1/2 transform -translate-y-1/2">
              <User className="h-4 w-4 text-gray-400" />
            </div>
            <select
              id={assigneeInputId}
              {...register('assignedUserId')}
              className="w-full pl-10 pr-3 py-2 border border-gray-300 dark:border-gray-700 rounded-lg focus:outline-none focus:ring-2 focus:ring-primary-500 focus:border-transparent dark:bg-gray-800 dark:text-white"
              disabled={!canAssign || !validProject || isLoadingUsers || assignees.isError}
            >
              <option value="">Select user...</option>
              {users.map((user) => (
                <option key={user.id} value={user.id}>
                  {user.firstName} {user.lastName} ({user.username})
                </option>
              ))}
            </select>
          </div>
          {assignees.isError && (
            <div role="alert" className="mt-1 text-sm text-red-600 dark:text-red-400">
              <p>Unable to load assignees for this project.</p>
              <Button type="button" variant="ghost" size="sm" onClick={() => void assignees.refetch()}>Retry</Button>
            </div>
          )}
          {validProject && assignees.isSuccess && users.length === 0 && (
            <p className="mt-1 text-sm text-gray-500 dark:text-gray-400">No eligible assignees for this project.</p>
          )}
          {errors.assignedUserId && (
            <p className="mt-1 text-sm text-red-600 dark:text-red-400">
              {errors.assignedUserId.message}
            </p>
          )}
        </div>
        
        <Input
          {...register('dueDate')}
          type="date"
          label="Due Date"
          leftIcon={<Calendar className="h-4 w-4 text-gray-400" />}
          error={errors.dueDate?.message}
        />
      </div>

      <div className="flex justify-end space-x-3 pt-4">
        <Button
          type="button"
          variant="secondary"
          onClick={onSuccess}
        >
          Cancel
        </Button>
        <Button
          type="submit"
          isLoading={isCreating || isUpdating}
          disabled={!validProject || isLoadingUsers || assignees.isError || !users.some(user => user.id.toString() === selectedAssigneeId)}
        >
          {task ? 'Update Task' : 'Create Task'}
        </Button>
      </div>
    </form>
  );
};

export default TaskForm;