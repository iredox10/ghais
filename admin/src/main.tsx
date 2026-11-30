import React, { useEffect, useState } from 'react';
import ReactDOM from 'react-dom/client';
import { QueryClientProvider } from '@tanstack/react-query';
import { RouterProvider } from '@tanstack/react-router';
import { queryClient } from './lib/queryClient';
import { router } from './router';
import { Login } from './routes/Login';
import { getStoredAuthToken, subscribeAuthChange } from './api/adminClient';
import './styles/globals.css';

const AuthGate: React.FC = () => {
  const [hasToken, setHasToken] = useState<boolean>(() => Boolean(getStoredAuthToken()));

  useEffect(() => {
    return subscribeAuthChange(() => {
      const authenticated = Boolean(getStoredAuthToken());
      if (!authenticated) queryClient.clear();
      setHasToken(authenticated);
    });
  }, []);

  if (!hasToken) {
    return (
      <Login
        onSuccess={() => {
          queryClient.invalidateQueries();
        }}
      />
    );
  }

  return <RouterProvider router={router} />;
};

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <QueryClientProvider client={queryClient}>
      <AuthGate />
    </QueryClientProvider>
  </React.StrictMode>
);
