import React from 'react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import '@testing-library/jest-dom/vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { IdeDeepLink } from '../components/IdeDeepLink';
import { ProjectProvider, useProject } from '../context/ProjectContext';
import { TransactionExplorerPage } from '../pages/TransactionExplorerPage';
import { CommandPalette } from '../components/CommandPalette';

describe('Gate 2 Frontend Security & Edge-Case Regression Tests', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  it('IdeDeepLink blocks unsafe javascript:/data:/vbscript: schemes in repositoryUrl (XSS)', () => {
    const { container } = render(
      <IdeDeepLink
        serviceName="checkout-api"
        attributes={{
          'code.filepath': 'src/CheckoutController.java',
          'code.lineno': '42',
        }}
        releases={[
          {
            id: 'rel-1',
            projectId: 'proj-1',
            serviceName: 'checkout-api',
            version: '1.0.0',
            commitSha: 'deadbeef',
            branch: 'main',
            repositoryUrl: 'javascript:alert(1)',
            sourceRoot: '/app',
            deployedBy: 'ci',
            deployedAt: new Date().toISOString(),
          },
        ]}
      />,
    );

    const links = Array.from(container.querySelectorAll('a'));
    const hrefs = links.map((a) => a.getAttribute('href') || '');
    for (const href of hrefs) {
      expect(href.toLowerCase()).not.toMatch(/^(javascript|data|vbscript):/);
    }
  });

  it('IdeDeepLink prevents path traversal (..) in code.filepath', () => {
    const { container } = render(
      <IdeDeepLink
        serviceName="checkout-api"
        attributes={{
          'code.filepath': '../../../../etc/passwd',
          'code.lineno': '10',
        }}
        releases={[
          {
            id: 'rel-1',
            projectId: 'proj-1',
            serviceName: 'checkout-api',
            version: '1.0.0',
            commitSha: 'deadbeef',
            branch: 'main',
            repositoryUrl: 'https://github.com/org/repo',
            sourceRoot: '/app/src',
            deployedBy: 'ci',
            deployedAt: new Date().toISOString(),
          },
        ]}
      />,
    );

    const vscodeLink = container.querySelector('a[title="Open in VS Code"]');
    const href = vscodeLink?.getAttribute('href') ?? '';
    expect(href).not.toContain('..');
  });

  it('TransactionExplorerPage does not enter a re-render/fetch loop when ?projectId= is invalid', async () => {
    window.history.replaceState({}, '', '/explorer?projectId=invalid-proj');

    let txFetchCount = 0;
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
        if (url.includes('/transactions?')) {
          txFetchCount++;
          if (txFetchCount > 15) {
            throw new Error(`Aborting infinite fetch loop (txFetchCount=${txFetchCount})`);
          }
        }
        return new Response('[]', { status: 200, headers: { 'Content-Type': 'application/json' } });
      }),
    );

    let renderCount = 0;
    function ActiveProbe() {
      const { activeProjectId } = useProject();
      renderCount++;
      if (renderCount > 30) {
        throw new Error(`Infinite render loop detected (renderCount=${renderCount}, activeProjectId=${activeProjectId})`);
      }
      return <div data-testid="active-proj">{activeProjectId ?? 'none'}</div>;
    }

    render(
      <MemoryRouter initialEntries={['/explorer?projectId=invalid-proj']}>
        <ProjectProvider>
          <ActiveProbe />
          <Routes>
            <Route path="/explorer" element={<TransactionExplorerPage />} />
          </Routes>
        </ProjectProvider>
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByTestId('active-proj')).toHaveTextContent('proj-1');
    });
    expect(txFetchCount).toBeLessThanOrEqual(5);
  });

  it('TransactionExplorerPage handles switching project via setActiveProjectId without reverting or looping', async () => {
    window.history.replaceState({}, '', '/explorer?projectId=proj-1');

    let txFetchCount = 0;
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
        if (url.includes('/transactions?')) {
          txFetchCount++;
          if (txFetchCount > 15) {
            throw new Error(`Aborting infinite fetch loop (txFetchCount=${txFetchCount})`);
          }
        }
        return new Response('[]', { status: 200, headers: { 'Content-Type': 'application/json' } });
      }),
    );

    let renderCount = 0;
    function Switcher() {
      const { activeProjectId, setActiveProjectId } = useProject();
      renderCount++;
      if (renderCount > 30) {
        throw new Error(`Infinite render loop detected (renderCount=${renderCount}, activeProjectId=${activeProjectId})`);
      }
      return (
        <div>
          <span data-testid="cur-proj">{activeProjectId ?? 'none'}</span>
          <button type="button" onClick={() => setActiveProjectId('proj-2')}>
            SwitchToProj2
          </button>
        </div>
      );
    }

    render(
      <MemoryRouter initialEntries={['/explorer?projectId=proj-1']}>
        <ProjectProvider>
          <Switcher />
          <Routes>
            <Route path="/explorer" element={<TransactionExplorerPage />} />
          </Routes>
        </ProjectProvider>
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByTestId('cur-proj')).toHaveTextContent('proj-1');
    });

    fireEvent.click(screen.getByRole('button', { name: 'SwitchToProj2' }));

    await waitFor(() => {
      expect(screen.getByTestId('cur-proj')).toHaveTextContent('proj-2');
    });
    expect(txFetchCount).toBeLessThanOrEqual(5);
  });

  it('TransactionExplorerPage handles malformed and null saved-view filterStateJson gracefully', async () => {
    window.history.replaceState({}, '', '/explorer?projectId=proj-1');

    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        if (url === '/v1/projects') {
          return new Response(
            JSON.stringify([{ id: 'proj-1', name: 'Alpha', environment: 'PRODUCTION', retentionDays: 30 }]),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          );
        }
        if (url.includes('/saved-views')) {
          return new Response(
            JSON.stringify([
              { id: 'v1', projectId: 'proj-1', name: 'BrokenJson', pageKey: 'explorer', filterStateJson: '{bad-json', createdAt: new Date().toISOString() },
              { id: 'v2', projectId: 'proj-1', name: 'NullJson', pageKey: 'explorer', filterStateJson: 'null', createdAt: new Date().toISOString() },
            ]),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          );
        }
        return new Response('[]', { status: 200, headers: { 'Content-Type': 'application/json' } });
      }),
    );

    render(
      <MemoryRouter initialEntries={['/explorer?projectId=proj-1']}>
        <ProjectProvider>
          <Routes>
            <Route path="/explorer" element={<TransactionExplorerPage />} />
          </Routes>
        </ProjectProvider>
      </MemoryRouter>,
    );

    const brokenBtn = await screen.findByRole('button', { name: 'BrokenJson' });
    const nullBtn = await screen.findByRole('button', { name: 'NullJson' });
    fireEvent.click(brokenBtn);
    fireEvent.click(nullBtn);
    expect(screen.getByText('Transaction Explorer')).toBeInTheDocument();
  });

  it('CommandPalette opens on Ctrl+K when focus is inside an input or textarea', async () => {
    function Harness() {
      const [open, setOpen] = React.useState(false);
      return (
        <MemoryRouter>
          <input aria-label="test-input" />
          <textarea aria-label="test-textarea" />
          <CommandPalette
            isOpen={open}
            onOpen={() => setOpen(true)}
            onClose={() => setOpen(false)}
            activeProjectId={null}
            onOpenOnboarding={() => {}}
            onToggleTheme={() => {}}
          />
        </MemoryRouter>
      );
    }

    render(<Harness />);
    const input = screen.getByLabelText('test-input');
    input.focus();
    fireEvent.keyDown(input, { key: 'k', ctrlKey: true, bubbles: true });
    await waitFor(() => {
      expect(screen.getByRole('dialog', { name: 'Global Command Palette' })).toBeInTheDocument();
    });
  });
});
