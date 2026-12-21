import React, { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { apiFetch } from '../lib/api';

export interface ProjectSummary {
  id: string;
  name: string;
  environment: string;
  retentionDays: number;
}

interface ProjectContextValue {
  projects: ProjectSummary[];
  activeProjectId: string | null;
  setActiveProjectId: (id: string) => void;
  rangeHours: number;
  setRangeHours: (hours: number) => void;
  refreshProjects: () => Promise<void>;
}

const ProjectContext = createContext<ProjectContextValue | null>(null);

function readProjectIdFromUrl(): string | null {
  try {
    return new URLSearchParams(window.location.search).get('projectId');
  } catch {
    return null;
  }
}

export function ProjectProvider({ children }: { children: React.ReactNode }) {
  const [projects, setProjects] = useState<ProjectSummary[]>([]);
  const [activeProjectId, setActiveProjectId] = useState<string | null>(() => readProjectIdFromUrl());
  const [rangeHours, setRangeHours] = useState<number>(24);

  const refreshProjects = useCallback(async () => {
    try {
      const list = await apiFetch<ProjectSummary[]>('/v1/projects');
      setProjects(list);
      if (list.length > 0) {
        const urlProjectId = readProjectIdFromUrl();
        setActiveProjectId((prev) => {
          if (prev && list.some((p) => p.id === prev)) {
            return prev;
          }
          if (urlProjectId && list.some((p) => p.id === urlProjectId)) {
            return urlProjectId;
          }
          return list[0].id;
        });
      } else {
        setActiveProjectId(null);
      }
    } catch {
      setProjects([]);
    }
  }, []);

  useEffect(() => {
    void refreshProjects();
  }, [refreshProjects]);

  return (
    <ProjectContext.Provider
      value={{ projects, activeProjectId, setActiveProjectId, rangeHours, setRangeHours, refreshProjects }}
    >
      {children}
    </ProjectContext.Provider>
  );
}

export function useProject(): ProjectContextValue {
  const ctx = useContext(ProjectContext);
  if (!ctx) throw new Error('useProject must be used within ProjectProvider');
  return ctx;
}
