import React from 'react';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import { AuthProvider, useAuth } from './context/AuthContext';
import { ProjectProvider } from './context/ProjectContext';
import { Layout } from './components/Layout';
import { LoginPage } from './pages/LoginPage';
import { OverviewPage } from './pages/OverviewPage';
import { ProjectsPage } from './pages/ProjectsPage';
import { TransactionExplorerPage } from './pages/TransactionExplorerPage';
import { ServiceMapPage } from './pages/ServiceMapPage';
import { KafkaMonitoringPage } from './pages/KafkaMonitoringPage';
import { ErrorsPage } from './pages/ErrorsPage';
import { PerformancePage } from './pages/PerformancePage';
import { SdkPage } from './pages/SdkPage';
import { TeamManagementPage } from './pages/TeamManagementPage';
import { SettingsPage } from './pages/SettingsPage';
import { UsagePage } from './pages/UsagePage';
import { LiveTailPage } from './pages/LiveTailPage';
import { BaselinesPage } from './pages/BaselinesPage';

function ProtectedRoutes() {
  const { user, loading } = useAuth();

  if (loading) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-slate-950 text-slate-400 text-sm">
        Loading FlowTrace...
      </div>
    );
  }

  if (!user) {
    return <LoginPage />;
  }

  return (
    <ProjectProvider>
      <Routes>
        <Route element={<Layout />}>
          <Route path="/" element={<OverviewPage />} />
          <Route path="/projects" element={<ProjectsPage />} />
          <Route path="/explorer" element={<TransactionExplorerPage />} />
          <Route path="/live-tail" element={<LiveTailPage />} />
          <Route path="/baselines" element={<BaselinesPage />} />
          <Route path="/service-map" element={<ServiceMapPage />} />
          <Route path="/kafka" element={<KafkaMonitoringPage />} />
          <Route path="/errors" element={<ErrorsPage />} />
          <Route path="/performance" element={<PerformancePage />} />
          <Route path="/sdk" element={<SdkPage />} />
          <Route path="/team" element={<TeamManagementPage />} />
          <Route path="/settings" element={<SettingsPage />} />
          <Route path="/usage" element={<UsagePage />} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Route>
      </Routes>
    </ProjectProvider>
  );
}

export function App() {
  return (
    <AuthProvider>
      <BrowserRouter>
        <ProtectedRoutes />
      </BrowserRouter>
    </AuthProvider>
  );
}

export default App;
