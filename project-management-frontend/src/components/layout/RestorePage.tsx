import { Navigate } from 'react-router-dom';
import { usePersistentState } from '../../hooks/usePersistentState';
import { isAppPage } from '../../utils/navigation';

export default function RestorePage() {
  const [page] = usePersistentState<string>('navigation.lastPage', '/dashboard', isAppPage);
  return <Navigate to={page} replace />;
}
