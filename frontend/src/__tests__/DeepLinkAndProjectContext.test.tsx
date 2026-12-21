import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import '@testing-library/jest-dom/vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { ProjectProvider, useProject } from '../context/ProjectContext';
import { TransactionExplorerPage } from '../pages/TransactionExplorerPage';

describe('ProjectContext & URL Deep Link Preservation', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('preserves ?projectId=... from URL on initial project load instead of overwriting with projects[0].id', async () => {
    window.history.replaceState({}, '', '/explorer?projectId=proj-2');

    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify([
            { id: 'proj-1', name: 'Alpha', environment: 'PRODUCTION', retentionDays: 30 },
            { id: 'proj-2', name: 'Beta', environment: 'STAGING', retentionDays: 30 },
          ]),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      ),
    );

    function ProjectProbe() {
      const { activeProjectId, projects } = useProject();
      return (
        <div>
          <span data-testid="active-project">{activeProjectId ?? 'none'}</span>
          <span data-testid="project-count">{projects.length}</span>
        </div>
      );
    }

    render(
      <ProjectProvider>
        <ProjectProbe />
      </ProjectProvider>,
    );

    await waitFor(() => {
      expect(screen.getByTestId('project-count')).toHaveTextContent('2');
    });
    expect(screen.getByTestId('active-project')).toHaveTextContent('proj-2');
  });

  it('restores deep-linked traceId, status, qaMode and displays parameterized SQL span masking in TransactionExplorerPage', async () => {
    const traceId = 'abcdef0123456789abcdef0123456789';
    window.history.replaceState({}, '', `/explorer?projectId=proj-2&traceId=${traceId}&status=ERROR&qaMode=true`);

    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url === '/v1/projects') {
          return new Response(
            JSON.stringify([
              { id: 'proj-1', name: 'Alpha', environment: 'PRODUCTION', retentionDays: 30 },
              { id: 'proj-2', name: 'Beta', environment: 'STAGING', retentionDays: 30 },
            ]),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          );
        }
        if (url.includes(`/v1/projects/proj-2/transactions/${traceId}`)) {
          return new Response(
            JSON.stringify({
              traceId,
              transactionId: 'TX-404',
              status: 'ERROR',
              totalDurationMicros: 52000,
              spans: [
                {
                  eventId: 'ev-1',
                  spanId: 'sp-1',
                  parentSpanId: null,
                  serviceName: 'ledger-service',
                  operationName: 'SELECT accounts',
                  eventType: 'DB',
                  status: 'ERROR',
                  durationMicros: 52000,
                  offsetFromTraceStartMicros: 0,
                  depth: 0,
                  kafkaTopic: null,
                  kafkaPartition: null,
                  kafkaOffset: null,
                  kafkaRetryCount: 0,
                  errorClass: 'SQLTimeoutException',
                  errorMessage: 'Lock wait timeout',
                  attributes: {
                    'db.system': 'postgresql',
                    'db.statement': 'SELECT * FROM accounts WHERE id = ? AND pin = ?',
                  },
                },
              ],
              nodes: [],
              edges: [],
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          );
        }
        return new Response('[]', { status: 200, headers: { 'Content-Type': 'application/json' } });
      }),
    );

    render(
      <MemoryRouter initialEntries={[`/explorer?projectId=proj-2&traceId=${traceId}&status=ERROR&qaMode=true`]}>
        <ProjectProvider>
          <Routes>
            <Route path="/explorer" element={<TransactionExplorerPage />} />
          </Routes>
        </ProjectProvider>
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByText(/Trace Lifecycle: TX-404/)).toBeInTheDocument();
    });

    expect(screen.getByText(/SQL \(postgresql\)/)).toBeInTheDocument();
    expect(screen.getByText(/SELECT \* FROM accounts WHERE id = \? AND pin = \?/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Transaction Story/i })).toBeInTheDocument();
  });
});
