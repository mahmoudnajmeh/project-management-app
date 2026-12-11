export const getApiError = (error: any, fallback: string): string => {
  const data = error?.response?.data;
  if (typeof data === 'string' && data.trim()) return data;
  const validation = data?.errors || data?.fieldErrors;
  if (validation && typeof validation === 'object') {
    const messages = Object.values(validation).flatMap((value: any) =>
      typeof value === 'string' ? [value] : value?.defaultMessage ? [value.defaultMessage] : []
    );
    if (messages.length) return messages.join('\n');
  }
  if (typeof data?.error === 'string') return data.error;
  if (typeof data?.message === 'string') return data.message;
  if (typeof data?.email === 'string') return data.email;
  return fallback;
};
